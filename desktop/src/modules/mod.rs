//! Native modules, by method prefix. The bridge has checked origin, grant and arguments before any of these runs.
pub mod clipboard;
pub mod files;
pub mod notifications;

use crate::{store::Store, types::{App, BridgeError, Outcome, Ui}};
use serde_json::{Map, Value};

pub struct Call<'a> {
    pub app: &'a App,
    pub method: &'a str,
    pub args: &'a Map<String, Value>,
    pub store: &'a Store,
    pub ui: &'a dyn Ui,
}

#[derive(Default)]
pub struct Modules {}

impl Modules {
    /// Blocking; runs on a worker thread.
    pub fn invoke(&self, call: &Call) -> Outcome {
        match call.method.split('.').next() {
            Some("files") => files::invoke(call),
            Some("clipboard") => clipboard::invoke(call),
            Some("notifications") => notifications::invoke(call),
            _ => Err(BridgeError::new("unsupported", format!("No module for {}", call.method))),
        }
    }
}
