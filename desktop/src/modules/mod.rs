//! Native modules, by method prefix. The bridge has checked origin, grant and arguments before any of these runs.
pub mod apps;
pub mod auth;
pub mod calendar;
pub mod clipboard;
pub mod files;
pub mod keystore;
pub mod notifications;

use crate::{registry::Registry, store::Store, types::{App, BridgeError, Outcome, Ui}};
use serde_json::{Map, Value};
use std::sync::Arc;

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

/// Asks macOS now for what these capabilities need, so its questions come right after the user allowed them and not in
/// the middle of using the app. A refusal shows up as an error at the first call.
pub fn ask_system(capabilities: &[String]) {
    if capabilities.iter().any(|c| c == "files.all") {
        files::ask_system();
    }
    if capabilities.iter().any(|c| c.starts_with("calendar.")) {
        let _ = calendar::ask_system();
    }
    if capabilities.iter().any(|c| c.starts_with("notifications.")) {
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
            _ => Err(BridgeError::new("unsupported", format!("No module for {}", call.method))),
        }
    }
}
