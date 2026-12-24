//! Types shared by every part.
use serde_json::{json, Value};
use std::{path::PathBuf, time::{Duration, Instant}};

/// The platform key in catalog.json.
pub const PLATFORM: &str = if cfg!(target_os = "macos") { "macos" } else { "linux" };

/// An installed web app.
#[derive(Clone, Debug, PartialEq, serde::Serialize, serde::Deserialize)]
pub struct App {
    /// Stable id: hex of the first 16 bytes of sha256(scope URL). Also names its storage profile.
    pub id: String,
    pub name: String,
    pub start_url: String,
    /// Every page the app may show starts with this URL.
    pub scope: String,
    /// `scheme://host[:port]`, as `Url::origin().ascii_serialization()` gives it.
    pub origin: String,
    pub capabilities: Vec<Declared>,
}

/// A capability the manifest declares, with its reason for the user.
#[derive(Clone, Debug, PartialEq, serde::Serialize, serde::Deserialize)]
pub struct Declared {
    pub id: String,
    pub reason: String,
}

/// A failed bridge call. Codes and names match `BridgeErrors` in android/bridge/core.
#[derive(Clone, Debug, PartialEq)]
pub struct BridgeError {
    pub code: &'static str,
    pub message: String,
}

pub type Outcome = Result<Value, BridgeError>;

impl BridgeError {
    pub fn new(code: &'static str, message: impl Into<String>) -> Self {
        Self { code, message: message.into() }
    }

    /// The `err.name` a page sees.
    pub fn name(&self) -> &'static str {
        match self.code {
            "unsupported" => "NotSupportedError",
            "not_granted" | "os_permission_missing" | "origin_mismatch" | "denied" => "NotAllowedError",
            "unavailable" | "in_use" | "bridge_not_ready" | "network_error" => "UnavailableError",
            "invalid_args" => "InvalidArgumentError",
            "cancelled" => "AbortError",
            _ => "OperationError",
        }
    }

    pub fn to_json(&self) -> Value {
        json!({ "name": self.name(), "code": self.code, "message": self.message })
    }
}

/// How long a click or key press in an app counts as "the user just asked for this", as on Android.
const TAP: Duration = Duration::from_secs(5);

/// Something an app's window does.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum WindowJob {
    Print,
    /// A small window over the others, this many times as wide as high.
    Pip(f64),
    /// Whether closing the window only hides it and the page goes on.
    KeepRunning(bool),
    /// Is it the window the user is in now?
    IsFront,
}

/// Native questions to the user. Each call blocks its (worker) thread until the user answers; never call it from
/// the main thread, which has to show the dialog.
pub trait Ui: Send + Sync {
    /// Asks whether `app` may use a capability. True = allowed.
    fn ask_grant(&self, app: &App, capability: &str, summary: &str, reason: &str) -> bool;
    /// Asks whether to install `app`, listing what it declares.
    fn ask_install(&self, app: &App) -> bool;
    /// Asks whether to install `app` from the app file `file` (its name): not signed, so only for files one trusts.
    fn ask_file_install(&self, app: &App, file: &str) -> bool;
    /// Asks to confirm one action that cannot be undone; `action` names its button.
    fn confirm(&self, app: &App, question: &str, action: &str) -> bool;
    /// When the user last clicked or typed in the app's window, or allowed it something.
    fn last_tap(&self, app: &App) -> Option<Instant>;
    fn recent_tap(&self, app: &App) -> bool {
        self.last_tap(app).is_some_and(|at| at.elapsed() < TAP)
    }
    /// Brings the app's window to the front.
    fn focus(&self, app: &App);
    /// The answer to `IsFront`; for the others, whether the window is there.
    fn window(&self, app: &App, job: WindowJob) -> bool;
    /// Tells Barebone that the files of the Agent-made app `slug` changed: it reads the manifest again and shows the app.
    fn applied(&self, slug: &str) -> Result<(), String>;
    /// Opens another installed app (its id).
    fn open_app(&self, id: &str) -> Result<(), String>;
    /// Folder picker; None = cancelled.
    fn pick_folder(&self, app: &App) -> Option<PathBuf>;
    /// File picker for these extensions; None = cancelled.
    fn pick_file(&self, app: &App, extensions: Vec<&'static str>) -> Option<PathBuf>;
    /// Save dialog with a suggested file name; None = cancelled.
    fn save_file(&self, app: &App, name: &str) -> Option<PathBuf>;
    /// Runs `job` on the main thread and waits for it (AppKit calls that need it).
    fn on_main(&self, job: Box<dyn FnOnce() + Send>);
}
