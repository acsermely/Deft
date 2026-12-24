//! The bridge protocol for one open page (peer of BareboneJsBridge.kt and BridgeService.invoke).
use crate::{
    catalog::Catalog,
    events,
    local,
    logs::{self, Log},
    modules::{self, Call, Modules},
    store::{Grant, Store},
    types::{App, BridgeError, Declared, Outcome, Ui, PLATFORM},
};
use serde_json::{json, Map, Value};
use std::collections::{HashMap, HashSet, VecDeque};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, RwLock};

const MAX_MESSAGE_BYTES: usize = 24 * 1024 * 1024;
const MAX_RUNNING_CALLS: usize = 32;
const MAX_SUBSCRIPTIONS: usize = 200;
const MAX_METHOD_CHARS: usize = 100;
const MAX_WAITING: usize = 100;

/// What every page shares.
pub struct Shared {
    pub catalog: Catalog,
    pub store: Store,
    pub modules: Modules,
    pub ui: Arc<dyn Ui>,
}

/// Where a message came from, as the webview (not the page) reports it.
#[derive(Clone, Debug)]
pub struct Sender {
    pub origin: String,
    pub main_frame: bool,
}

pub struct Session {
    app: App,
    /// What the app declares now. It changes while the window is open, when the website's manifest is read again.
    capabilities: RwLock<Vec<Declared>>,
    backend: Arc<dyn Backend>,
    reply: Arc<dyn Fn(Value) + Send + Sync>,
    /// Checked and set under this lock, so nothing is posted after `close`.
    closed: Mutex<bool>,
    /// Subscription ids per event name.
    subs: Mutex<HashMap<String, HashSet<String>>>,
    /// Events of the [`events::kept`] kind that nobody listened to yet. Taken after `subs` when both are held.
    waiting: Mutex<VecDeque<(String, Value)>>,
    running: AtomicUsize,
    /// Capabilities refused while this window is open. Not stored: a refusal must not lock the app out for good.
    refused: Mutex<HashSet<String>>,
    /// One question to the user at a time: parallel calls wait here instead of asking again.
    question: Mutex<()>,
    /// The errors of an agent-made app for `develop.logs`. None for an installed website: its console may hold
    /// private data, so nothing of it is kept.
    log: Option<Arc<Log>>,
}

/// Everything a session needs from the catalog, store, modules and UI. `Live` is the real one.
trait Backend: Send + Sync {
    fn capabilities(&self) -> Vec<String>;
    fn methods(&self) -> Vec<String>;
    fn events(&self) -> Vec<String>;
    fn capability_for(&self, method: &str) -> Option<String>;
    fn methods_of(&self, capability: &str) -> Vec<String>;
    fn summary(&self, capability: &str) -> String;
    fn validate(&self, method: &str, args: &Map<String, Value>) -> Result<(), BridgeError>;
    fn grant(&self, capability: &str) -> Option<Grant>;
    fn set_grant(&self, capability: &str, grant: Grant) -> Result<(), String>;
    fn ask(&self, capability: &str, summary: &str, reason: &str) -> bool;
    fn log(&self, capability: &str, method: &str, outcome: &str);
    fn run(&self, method: &str, args: &Map<String, Value>) -> Outcome;
    fn capability_of_event(&self, event: &str) -> Option<String>;
    /// Stops what the page left running.
    fn release(&self);
}

/// The log of an agent-made app, in the data folder. None for an installed website.
fn log_for(app: &App, data_dir: &Path) -> Option<Arc<Log>> {
    local::slug_of(&app.origin).map(|slug| Arc::new(Log::open(data_dir, slug)))
}

/// The file capabilities that reach only what the user picks. files.all is a real question.
pub fn is_folder_only(capability: &str) -> bool {
    capability.starts_with("files.") && capability != "files.all"
}

/// The shared state seen through one app.
struct Live {
    shared: Arc<Shared>,
    app: App,
}

impl Backend for Live {
    fn capabilities(&self) -> Vec<String> { self.shared.catalog.capabilities() }
    fn methods(&self) -> Vec<String> { self.shared.catalog.methods() }
    fn events(&self) -> Vec<String> { self.shared.catalog.events() }
    fn capability_for(&self, method: &str) -> Option<String> {
        self.shared.catalog.capability_for(method).map(str::to_string)
    }
    fn methods_of(&self, capability: &str) -> Vec<String> { self.shared.catalog.methods_of(capability) }
    fn summary(&self, capability: &str) -> String { self.shared.catalog.summary(capability).to_string() }
    fn validate(&self, method: &str, args: &Map<String, Value>) -> Result<(), BridgeError> {
        self.shared.catalog.validate(method, args)
    }
    fn grant(&self, capability: &str) -> Option<Grant> {
        // For files, choosing the folder is the question: without one these calls reach nothing.
        let files = is_folder_only(capability).then_some(Grant::Granted);
        self.shared.store.grant(&self.app.id, capability).or(files)
    }
    fn set_grant(&self, capability: &str, grant: Grant) -> Result<(), String> {
        self.shared.store.set_grant(&self.app.id, capability, grant)
    }
    fn ask(&self, capability: &str, summary: &str, reason: &str) -> bool {
        self.shared.ui.ask_grant(&self.app, capability, summary, reason)
    }
    fn log(&self, capability: &str, method: &str, outcome: &str) {
        self.shared.store.log(&self.app.id, capability, method, outcome);
    }
    fn run(&self, method: &str, args: &Map<String, Value>) -> Outcome {
        self.shared.modules.invoke(&Call {
            app: &self.app,
            method,
            args,
            store: &self.shared.store,
            ui: &*self.shared.ui,
        })
    }
    fn capability_of_event(&self, event: &str) -> Option<String> {
        self.shared.catalog.capability_of_event(event).map(str::to_string)
    }
    fn release(&self) { modules::release(&self.app.id) }
}

/// Holds one running-call slot until its call ends, even if the call panics.
struct Slot(Arc<Session>);

impl Slot {
    fn session(&self) -> &Arc<Session> { &self.0 }
}

impl Drop for Slot {
    fn drop(&mut self) {
        self.0.running.fetch_sub(1, Ordering::SeqCst);
    }
}

impl Session {
    /// `reply` posts one JSON message to the page; it may be called from any thread.
    pub fn new(app: App, shared: Arc<Shared>, reply: Arc<dyn Fn(Value) + Send + Sync>) -> Arc<Self> {
        let log = log_for(&app, shared.store.dir());
        let backend = Arc::new(Live { shared, app: app.clone() });
        Self::with_backend(app, backend, reply, log)
    }

    fn with_backend(
        app: App,
        backend: Arc<dyn Backend>,
        reply: Arc<dyn Fn(Value) + Send + Sync>,
        log: Option<Arc<Log>>,
    ) -> Arc<Self> {
        Arc::new(Self {
            capabilities: RwLock::new(app.capabilities.clone()),
            app,
            backend,
            reply,
            closed: Mutex::new(false),
            subs: Mutex::new(HashMap::new()),
            waiting: Mutex::new(VecDeque::new()),
            running: AtomicUsize::new(0),
            refused: Mutex::new(HashSet::new()),
            question: Mutex::new(()),
            log,
        })
    }

    /// One raw message from the page. Returns at once; calls run on their own thread.
    pub fn on_message(self: &Arc<Self>, raw: &str, from: &Sender) {
        if self.is_closed() || !from.main_frame || from.origin != self.app.origin {
            return;
        }
        if raw.len() > MAX_MESSAGE_BYTES {
            return;
        }
        let msg = match serde_json::from_str::<Value>(raw) {
            Ok(Value::Object(msg)) => msg,
            _ => return,
        };
        match text(&msg, "type") {
            Some("hello") => self.hello(),
            Some("ping") => {
                let id = text(&msg, "id").unwrap_or("");
                self.post(result(id, Ok(json!(true))));
            }
            Some("subscribe") => self.subscribe(&msg),
            Some("unsubscribe") => self.unsubscribe(&msg),
            Some("invoke") => self.invoke(&msg),
            Some("log") => self.page_log(&msg),
            _ => {}
        }
    }

    /// An error or warning the page's own script reported (see `init_script`). Only the two levels, and only from the
    /// console: the page cannot write anything else into the log.
    fn page_log(&self, msg: &Map<String, Value>) {
        let Some(log) = &self.log else { return };
        let level = match text(msg, "level") {
            Some(level @ ("error" | "warn")) => level,
            _ => return,
        };
        let Some(message) = text(msg, "message") else { return };
        let url = text(msg, "url").filter(|u| !u.is_empty()).map(|u| logs::local_url(u, &self.app.origin));
        let line = msg.get("line").and_then(Value::as_i64);
        log.add(level, "console", message, url, line);
    }

    /// The page's process crashed (the webview reports it). Its own error, for `develop.logs`.
    pub fn crashed(&self) {
        self.record("error", "crash", "the page's process crashed", None, None);
    }

    /// The Agent applied a new version: the errors of the old one go.
    pub fn clear_log(&self) {
        if let Some(log) = &self.log {
            log.clear();
        }
    }

    /// Adds a line to the log unless the page is closed or the app keeps no log.
    fn record(&self, level: &str, source: &str, message: &str, url: Option<String>, line: Option<i64>) {
        if let Some(log) = &self.log {
            if !self.is_closed() {
                log.add(level, source, message, url, line);
            }
        }
    }

    /// A call that failed or was refused: its method and the error, never its arguments. A confirm sheet the user
    /// declined is the user's answer, not an error (the same rule as Android's).
    fn record_failure(&self, method: &str, err: &BridgeError) {
        if err.code == "cancelled" || err.message == USER_DENIED {
            return;
        }
        let level = if err.code == "failed" { "error" } else { "warn" };
        let text = if err.message.is_empty() {
            format!("{method}: {}", err.code)
        } else {
            format!("{method}: {} {}", err.code, err.message)
        };
        self.record(level, "bridge", &text, None, None);
    }

    /// The page is gone: no replies after this. Its errors are written now.
    pub fn close(&self) {
        *lock(&self.closed) = true;
        lock(&self.subs).clear();
        self.backend.release();
        if let Some(log) = &self.log {
            log.flush();
        }
    }

    /// Hands one event to the page if it holds the capability and listens.
    pub fn emit(&self, event: &str, payload: Value) {
        let Some(cap) = self.backend.capability_of_event(event) else { return };
        if self.declared(&cap).is_none() || self.grant(&cap) != Some(Grant::Granted) {
            return;
        }
        let subs = lock(&self.subs);
        if subs.contains_key(event) {
            drop(subs);
            self.post(event_message(event, payload));
        } else if events::kept(event) {
            let mut waiting = lock(&self.waiting);
            waiting.push_back((event.to_string(), payload));
            if waiting.len() > MAX_WAITING {
                waiting.pop_front();
            }
        }
    }

    fn is_closed(&self) -> bool {
        *lock(&self.closed)
    }

    /// Posts unless closed. The lock is held during the post so `close` cannot overlap it.
    fn post(&self, msg: Value) {
        let closed = lock(&self.closed);
        if !*closed {
            (self.reply)(msg);
        }
    }

    /// The capabilities the app declares now, as the window's app takes them over from a new reading of its manifest. A
    /// new one is asked at its first use; a dropped one is refused as undeclared from now on. The page gets the grant
    /// fields again, as it does after an answer, because its `ready` payload is out of date.
    pub fn set_capabilities(&self, capabilities: Vec<Declared>) {
        *self.capabilities.write().unwrap_or_else(|e| e.into_inner()) = capabilities;
        self.post(json!({ "type": "grants", "v": 1 }).merged(self.state_fields()));
    }

    /// A page that starts (again): whatever the page before it left running stops.
    fn hello(&self) {
        lock(&self.subs).clear();
        self.backend.release();
        let build = json!({
            "platform": PLATFORM,
            "capabilities": self.backend.capabilities(),
            "methods": self.backend.methods(),
            "events": self.backend.events(),
        });
        let mut msg = self.state_fields();
        msg["type"] = json!("ready");
        msg["v"] = json!(1);
        msg["appId"] = json!(self.app.id);
        msg["build"] = build;
        self.post(msg);
    }

    fn subscribe(&self, msg: &Map<String, Value>) {
        let (Some(id), Some(event)) = (text(msg, "id"), text(msg, "event")) else { return };
        let mut subs = lock(&self.subs);
        let total: usize = subs.values().map(HashSet::len).sum();
        if total >= MAX_SUBSCRIPTIONS {
            return;
        }
        subs.entry(event.to_string()).or_default().insert(id.to_string());
        let mut waiting = lock(&self.waiting);
        let (now, later): (VecDeque<_>, VecDeque<_>) =
            std::mem::take(&mut *waiting).into_iter().partition(|(name, _)| name == event);
        *waiting = later;
        drop((waiting, subs));
        for (name, payload) in now {
            self.post(event_message(&name, payload));
        }
    }

    fn unsubscribe(&self, msg: &Map<String, Value>) {
        let (Some(id), Some(event)) = (text(msg, "id"), text(msg, "event")) else { return };
        let mut subs = lock(&self.subs);
        if let Some(ids) = subs.get_mut(event) {
            ids.remove(id);
            if ids.is_empty() {
                subs.remove(event);
            }
        }
    }

    fn invoke(self: &Arc<Self>, msg: &Map<String, Value>) {
        let id = match text(msg, "id") {
            Some(id) if !id.is_empty() => id.to_string(),
            _ => return,
        };
        // The page picks this text and refusals log it, so a huge one must not fill the audit log.
        let method: String = text(msg, "method").unwrap_or("").chars().take(MAX_METHOD_CHARS).collect();
        let args = msg.get("args").cloned().unwrap_or(Value::Null);
        if self.running.fetch_add(1, Ordering::SeqCst) >= MAX_RUNNING_CALLS {
            self.running.fetch_sub(1, Ordering::SeqCst);
            let err = self.refuse("", &method, BridgeError::new("rate_limited", "Too many calls at once"));
            return self.post(result(&id, err));
        }
        let slot = Slot(Arc::clone(self));
        let job_id = id.clone();
        let name = method.clone();
        let spawned = std::thread::Builder::new().name("bridge-call".into()).spawn(move || {
            let outcome = slot.session().call_guarded(&method, &args);
            slot.session().post(result(&job_id, outcome));
        });
        if spawned.is_err() {
            // The failed closure is dropped, which releases the slot.
            let err = BridgeError::new("failed", "Could not start the call");
            self.record_failure(&name, &err);
            self.post(result(&id, Err(err)));
        }
    }

    /// Runs one call; a panic anywhere in it becomes a `failed` error, never a missing reply.
    fn call_guarded(&self, method: &str, args: &Value) -> Outcome {
        match catch_unwind(AssertUnwindSafe(|| self.call(method, args))) {
            Ok(outcome) => outcome,
            Err(_) => self.refuse("", method, BridgeError::new("failed", "The module crashed")),
        }
    }

    fn call(&self, method: &str, args: &Value) -> Outcome {
        let args = match args {
            Value::Null => Map::new(),
            Value::Object(args) => args.clone(),
            _ => return self.refuse("", method, BridgeError::new("invalid_args", "args must be an object")),
        };
        let Some(cap) = self.backend.capability_for(method) else {
            return self.refuse("", method, BridgeError::new("unsupported", format!("No method {method}")));
        };
        // "" = a method open to every app.
        let declared = self.declared(&cap);
        if declared.is_none() && !cap.is_empty() {
            return self.refuse(&cap, method, not_granted(format!("{cap} is not declared")));
        }
        if let Err(err) = self.backend.validate(method, &args) {
            return self.refuse(&cap, method, err);
        }
        if let Some(declared) = declared {
            match self.grant(&cap) {
                Some(Grant::Granted) => {}
                Some(Grant::Denied) => {
                    return self.refuse(&cap, method, not_granted(format!("{cap} is revoked")));
                }
                None => {
                    if let Err(err) = self.ask_user(&cap, &declared.reason) {
                        return self.refuse(&cap, method, err);
                    }
                }
            }
        }
        if self.is_closed() {
            return self.refuse(&cap, method, BridgeError::new("failed", "The page is closed"));
        }
        let outcome = self.backend.run(method, &args);
        let code = match &outcome {
            Ok(_) => "ok",
            Err(err) => err.code,
        };
        self.backend.log(&cap, method, code);
        if let Err(err) = &outcome {
            self.record_failure(method, err);
        }
        outcome
    }

    /// Asks the user about a capability nobody has decided yet. Ok = granted.
    fn ask_user(&self, cap: &str, reason: &str) -> Result<(), BridgeError> {
        let _turn = lock(&self.question);
        // A call that waited here may find the answer already stored.
        match self.grant(cap) {
            Some(Grant::Granted) => return Ok(()),
            Some(Grant::Denied) => return Err(not_granted(format!("{cap} was refused"))),
            None => {}
        }
        let allowed = self.backend.ask(cap, &self.backend.summary(cap), reason);
        // The window closed with the question open: nobody answered, so nothing is stored.
        if self.is_closed() {
            return Err(not_granted(format!("{cap} was not decided")));
        }
        if allowed {
            self.backend.set_grant(cap, Grant::Granted).map_err(|e| BridgeError::new("failed", e))?;
        } else {
            lock(&self.refused).insert(cap.to_string());
        }
        self.post(json!({ "type": "grants", "v": 1 }).merged(self.state_fields()));
        if allowed {
            Ok(())
        } else {
            Err(not_granted(format!("{cap} was refused")))
        }
    }

    fn grant(&self, cap: &str) -> Option<Grant> {
        if lock(&self.refused).contains(cap) { Some(Grant::Denied) } else { self.backend.grant(cap) }
    }

    fn refuse(&self, cap: &str, method: &str, err: BridgeError) -> Outcome {
        self.backend.log(cap, method, err.code);
        self.record_failure(method, &err);
        Err(err)
    }

    fn declared(&self, cap: &str) -> Option<Declared> {
        self.capabilities().into_iter().find(|d| d.id == cap)
    }

    fn capabilities(&self) -> Vec<Declared> {
        self.capabilities.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    /// The grant fields of `ready` and `grants`: what the page may call, and each capability's state.
    fn state_fields(&self) -> Value {
        let mut allowed = self.backend.methods_of("");
        let mut askable = allowed.clone();
        let mut caps = Vec::new();
        for d in &self.capabilities() {
            let grant = self.grant(&d.id);
            if grant != Some(Grant::Denied) {
                askable.extend(self.backend.methods_of(&d.id));
            }
            if grant == Some(Grant::Granted) {
                caps.push(d.id.clone());
                allowed.extend(self.backend.methods_of(&d.id));
            }
        }
        let mut states = Map::new();
        for cap in self.backend.capabilities() {
            let state = if self.declared(&cap).is_none() {
                "undeclared"
            } else {
                match self.grant(&cap) {
                    Some(Grant::Granted) => "granted",
                    Some(Grant::Denied) => "denied",
                    None => "prompt",
                }
            };
            states.insert(cap, json!(state));
        }
        json!({ "allowed": allowed, "askable": askable, "caps": caps, "states": states })
    }
}

/// Merges `extra`'s fields into `base` (both JSON objects).
trait Merged {
    fn merged(self, extra: Value) -> Value;
}

impl Merged for Value {
    fn merged(mut self, extra: Value) -> Value {
        if let (Value::Object(base), Value::Object(extra)) = (&mut self, extra) {
            base.extend(extra);
        }
        self
    }
}

fn result(id: &str, outcome: Outcome) -> Value {
    match outcome {
        Ok(value) => json!({ "type": "result", "v": 1, "id": id, "ok": true, "value": value }),
        Err(err) => json!({ "type": "result", "v": 1, "id": id, "ok": false, "error": err.to_json() }),
    }
}

fn event_message(name: &str, payload: Value) -> Value {
    json!({ "type": "event", "v": 1, "name": name, "payload": payload })
}

/// The message of a confirm sheet the user declined (the modules answer with it).
const USER_DENIED: &str = "User denied this action";

fn not_granted(message: String) -> BridgeError {
    BridgeError::new("not_granted", message)
}

fn text<'a>(msg: &'a Map<String, Value>, key: &str) -> Option<&'a str> {
    msg.get(key)?.as_str()
}

/// A poisoned lock (a panic while held) must not break later calls.
fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc;
    use std::time::Duration;

    type Run = fn(&str, &Map<String, Value>) -> Outcome;

    /// A backend with two build capabilities that use the catalog's shape, a sleep in `ask` so parallel
    /// calls overlap, and a `run` that tests can make return errors or panic.
    struct Fake {
        grants: Mutex<HashMap<String, Grant>>,
        asks: AtomicUsize,
        answer: bool,
        ask_ms: u64,
        logs: Mutex<Vec<String>>,
        run: Run,
    }

    impl Fake {
        fn new(answer: bool, grants: &[(&str, Grant)]) -> Self {
            Self {
                grants: Mutex::new(grants.iter().map(|(c, g)| (c.to_string(), *g)).collect()),
                asks: AtomicUsize::new(0),
                answer,
                ask_ms: 0,
                logs: Mutex::new(Vec::new()),
                run: |method, _| Ok(json!(format!("ran {method}"))),
            }
        }
    }

    impl Backend for Fake {
        fn capabilities(&self) -> Vec<String> {
            ["camera", "clipboard", "files", "notifications"].map(String::from).to_vec()
        }
        fn methods(&self) -> Vec<String> {
            ["camera.snap", "clipboard.read", "clipboard.write", "files.read", "notifications.show"]
                .map(String::from)
                .to_vec()
        }
        fn events(&self) -> Vec<String> { vec!["clipboard.changed".into()] }
        fn capability_for(&self, method: &str) -> Option<String> {
            let cap = match method {
                "camera.snap" => "camera",
                "clipboard.read" | "clipboard.write" => "clipboard",
                "files.read" => "files",
                "notifications.show" => "notifications",
                _ => return None,
            };
            Some(cap.to_string())
        }
        fn methods_of(&self, capability: &str) -> Vec<String> {
            self.methods().into_iter().filter(|m| self.capability_for(m).as_deref() == Some(capability)).collect()
        }
        fn summary(&self, capability: &str) -> String { format!("summary of {capability}") }
        fn validate(&self, method: &str, args: &Map<String, Value>) -> Result<(), BridgeError> {
            if method == "clipboard.write" && args.get("text").and_then(Value::as_str).is_none() {
                return Err(BridgeError::new("invalid_args", "text is required"));
            }
            Ok(())
        }
        fn grant(&self, capability: &str) -> Option<Grant> {
            lock(&self.grants).get(capability).copied()
        }
        fn set_grant(&self, capability: &str, grant: Grant) -> Result<(), String> {
            lock(&self.grants).insert(capability.to_string(), grant);
            Ok(())
        }
        fn ask(&self, _capability: &str, _summary: &str, _reason: &str) -> bool {
            self.asks.fetch_add(1, Ordering::SeqCst);
            std::thread::sleep(Duration::from_millis(self.ask_ms));
            self.answer
        }
        fn log(&self, capability: &str, method: &str, outcome: &str) {
            lock(&self.logs).push(format!("{capability} {method} {outcome}"));
        }
        fn run(&self, method: &str, args: &Map<String, Value>) -> Outcome {
            (self.run)(method, args)
        }
        fn capability_of_event(&self, event: &str) -> Option<String> {
            let cap = match event {
                "clipboard.changed" => "clipboard",
                "alarms.fired" => "camera",
                _ => return None,
            };
            Some(cap.into())
        }
        fn release(&self) {}
    }

    struct Rig {
        session: Arc<Session>,
        rx: mpsc::Receiver<Value>,
        fake: Arc<Fake>,
    }

    fn app(declared: &[&str]) -> App {
        App {
            id: "app1".into(),
            name: "Test".into(),
            start_url: "https://app.example/".into(),
            scope: "https://app.example/".into(),
            origin: "https://app.example".into(),
            capabilities: declared
                .iter()
                .map(|c| Declared { id: c.to_string(), reason: format!("needs {c}") })
                .collect(),
        }
    }

    fn rig(declared: &[&str], fake: Fake) -> Rig {
        rig_with(app(declared), fake, None)
    }

    fn rig_with(app: App, fake: Fake, log: Option<Arc<Log>>) -> Rig {
        let (tx, rx) = mpsc::channel();
        let tx = Mutex::new(tx);
        let reply: Arc<dyn Fn(Value) + Send + Sync> = Arc::new(move |v| {
            let _ = lock(&tx).send(v);
        });
        let fake = Arc::new(fake);
        let backend: Arc<dyn Backend> = fake.clone();
        let session = Session::with_backend(app, backend, reply, log);
        Rig { session, rx, fake }
    }

    /// An agent-made app, `notes`, with a folder that has its manifest, so its log is written under `dir`.
    fn local_app() -> App {
        App {
            id: "notes1".into(),
            name: "Notes".into(),
            start_url: "barebone-app://notes/".into(),
            scope: "barebone-app://notes/".into(),
            origin: "barebone-app://notes".into(),
            capabilities: vec![Declared { id: "clipboard".into(), reason: "needs clipboard".into() }],
        }
    }

    fn local_rig(dir: &Path, fake: Fake) -> Rig {
        local::create(dir, "notes").unwrap();
        rig_with(local_app(), fake, log_for(&local_app(), dir))
    }

    /// Closes the session (which writes its log) and reads the log back, as the Agent does.
    fn logged(r: &Rig, dir: &Path) -> Value {
        r.session.close();
        logs::read(dir, "notes", None)
    }

    fn from(origin: &str, main_frame: bool) -> Sender {
        Sender { origin: origin.into(), main_frame }
    }

    fn page(r: &Rig, raw: &str) {
        r.session.on_message(raw, &from("https://app.example", true));
    }

    fn next(r: &Rig) -> Value {
        r.rx.recv_timeout(Duration::from_secs(5)).expect("a reply")
    }

    fn silent(r: &Rig) {
        assert!(r.rx.recv_timeout(Duration::from_millis(150)).is_err(), "unexpected reply");
    }

    fn error_code(v: &Value) -> &str {
        assert_eq!(v["ok"], json!(false), "{v}");
        v["error"]["code"].as_str().unwrap()
    }

    #[test]
    fn wrong_origin_is_dropped() {
        let r = rig(&["clipboard"], Fake::new(true, &[]));
        r.session.on_message(r#"{"type":"hello","v":1}"#, &from("https://evil.example", true));
        r.session.on_message(r#"{"type":"ping","id":"a"}"#, &from("https://evil.example", true));
        silent(&r);
    }

    #[test]
    fn sub_frame_is_dropped() {
        let r = rig(&["clipboard"], Fake::new(true, &[]));
        r.session.on_message(r#"{"type":"hello","v":1}"#, &from("https://app.example", false));
        silent(&r);
    }

    #[test]
    fn bad_messages_are_dropped() {
        let r = rig(&["clipboard"], Fake::new(true, &[]));
        page(&r, "not json");
        page(&r, "[1,2]");
        page(&r, r#""hello""#);
        page(&r, r#"{"type":"nope"}"#);
        silent(&r);
    }

    #[test]
    fn hello_reports_each_state() {
        let r = rig(
            &["clipboard", "files", "notifications"],
            Fake::new(true, &[("clipboard", Grant::Granted), ("files", Grant::Denied), ("camera", Grant::Granted)]),
        );
        page(&r, r#"{"type":"hello","v":1}"#);
        let ready = next(&r);
        assert_eq!(ready["type"], "ready");
        assert_eq!(ready["v"], 1);
        assert_eq!(ready["appId"], "app1");
        assert_eq!(ready["states"]["clipboard"], "granted");
        assert_eq!(ready["states"]["files"], "denied");
        assert_eq!(ready["states"]["notifications"], "prompt");
        // Granted in the store but not declared by the app: undeclared, and not allowed.
        assert_eq!(ready["states"]["camera"], "undeclared");
        assert_eq!(ready["caps"], json!(["clipboard"]));
        assert_eq!(ready["allowed"], json!(["clipboard.read", "clipboard.write"]));
        assert_eq!(ready["askable"], json!(["clipboard.read", "clipboard.write", "notifications.show"]));
        assert_eq!(ready["build"]["platform"], PLATFORM);
        assert_eq!(ready["build"]["capabilities"], json!(["camera", "clipboard", "files", "notifications"]));
        assert_eq!(ready["build"]["events"], json!(["clipboard.changed"]));
    }

    #[test]
    fn a_session_takes_over_capabilities_declared_later() {
        let r = rig(&["clipboard"], Fake::new(true, &[("clipboard", Grant::Granted)]));
        page(&r, r#"{"type":"hello"}"#);
        assert_eq!(next(&r)["type"], "ready");
        // The new reading of the manifest: camera comes, clipboard goes. The page gets the grant fields again.
        r.session.set_capabilities(vec![Declared { id: "camera".into(), reason: "needs camera".into() }]);
        let grants = next(&r);
        assert_eq!(grants["type"], "grants");
        assert_eq!(grants["caps"], json!([]));
        assert_eq!(grants["states"]["camera"], "prompt");
        assert_eq!(grants["states"]["clipboard"], "undeclared");
        // The dropped one is refused as undeclared; the new one is asked at its first use.
        page(&r, r#"{"type":"invoke","v":1,"id":"c1","method":"clipboard.read","args":{}}"#);
        let refused = next(&r);
        assert_eq!(refused["ok"], false);
        assert_eq!(refused["error"]["code"], "not_granted");
        page(&r, r#"{"type":"invoke","v":1,"id":"c2","method":"camera.snap","args":{}}"#);
        assert_eq!(next(&r)["type"], "grants");
        assert_eq!(next(&r), json!({"type":"result","v":1,"id":"c2","ok":true,"value":"ran camera.snap"}));
        assert_eq!(r.fake.asks.load(Ordering::SeqCst), 1);
    }

    #[test]
    fn ping_replies_true() {
        let r = rig(&[], Fake::new(true, &[]));
        page(&r, r#"{"type":"ping","id":"p1"}"#);
        assert_eq!(next(&r), json!({"type":"result","v":1,"id":"p1","ok":true,"value":true}));
    }

    #[test]
    fn subscriptions_send_no_reply() {
        let r = rig(&[], Fake::new(true, &[]));
        page(&r, r#"{"type":"subscribe","v":1,"id":"s1","event":"clipboard.changed"}"#);
        page(&r, r#"{"type":"unsubscribe","v":1,"id":"s1","event":"clipboard.changed"}"#);
        silent(&r);
    }

    #[test]
    fn undeclared_capability_is_refused() {
        let r = rig(&["clipboard"], Fake::new(true, &[("files", Grant::Granted)]));
        page(&r, r#"{"type":"invoke","v":1,"id":"c1","method":"files.read","args":{}}"#);
        let v = next(&r);
        assert_eq!(error_code(&v), "not_granted");
        assert_eq!(v["error"]["message"], "files is not declared");
        assert_eq!(v["error"]["name"], "NotAllowedError");
        assert_eq!(r.fake.asks.load(Ordering::SeqCst), 0);
    }

    #[test]
    fn unknown_method_is_unsupported() {
        let r = rig(&["clipboard"], Fake::new(true, &[]));
        page(&r, r#"{"type":"invoke","v":1,"id":"c1","method":"gps.read"}"#);
        assert_eq!(error_code(&next(&r)), "unsupported");
    }

    #[test]
    fn revoked_capability_is_refused_without_asking() {
        let r = rig(&["clipboard"], Fake::new(true, &[("clipboard", Grant::Denied)]));
        page(&r, r#"{"type":"invoke","v":1,"id":"c1","method":"clipboard.read","args":{}}"#);
        let v = next(&r);
        assert_eq!(error_code(&v), "not_granted");
        assert_eq!(v["error"]["message"], "clipboard is revoked");
        assert_eq!(r.fake.asks.load(Ordering::SeqCst), 0);
    }

    #[test]
    fn granted_call_runs_and_logs_ok() {
        let r = rig(&["clipboard"], Fake::new(true, &[("clipboard", Grant::Granted)]));
        page(&r, r#"{"type":"invoke","v":1,"id":"c1","method":"clipboard.read","args":null}"#);
        assert_eq!(next(&r), json!({"type":"result","v":1,"id":"c1","ok":true,"value":"ran clipboard.read"}));
        assert_eq!(*lock(&r.fake.logs), vec!["clipboard clipboard.read ok".to_string()]);
    }

    #[test]
    fn ask_allowed_is_stored_and_asked_once_for_parallel_calls() {
        let mut fake = Fake::new(true, &[]);
        fake.ask_ms = 150;
        let r = rig(&["clipboard"], fake);
        page(&r, r#"{"type":"invoke","v":1,"id":"c1","method":"clipboard.read","args":{}}"#);
        page(&r, r#"{"type":"invoke","v":1,"id":"c2","method":"clipboard.read","args":{}}"#);
        let mut seen = Vec::new();
        for _ in 0..3 {
            seen.push(next(&r));
        }
        let grants: Vec<_> = seen.iter().filter(|v| v["type"] == "grants").collect();
        assert_eq!(grants.len(), 1);
        assert_eq!(grants[0]["allowed"], json!(["clipboard.read", "clipboard.write"]));
        for id in ["c1", "c2"] {
            let v = seen.iter().find(|v| v["id"] == id).expect("result");
            assert_eq!(v["ok"], json!(true), "{v}");
        }
        assert_eq!(r.fake.asks.load(Ordering::SeqCst), 1);
        assert_eq!(r.fake.grant("clipboard"), Some(Grant::Granted));
    }

    #[test]
    fn ask_refused_is_asked_once_for_parallel_calls() {
        let mut fake = Fake::new(false, &[]);
        fake.ask_ms = 150;
        let r = rig(&["clipboard"], fake);
        page(&r, r#"{"type":"invoke","v":1,"id":"c1","method":"clipboard.read","args":{}}"#);
        page(&r, r#"{"type":"invoke","v":1,"id":"c2","method":"clipboard.read","args":{}}"#);
        let mut seen = Vec::new();
        for _ in 0..3 {
            seen.push(next(&r));
        }
        assert_eq!(seen.iter().filter(|v| v["type"] == "grants").count(), 1);
        let grants = seen.iter().find(|v| v["type"] == "grants").unwrap();
        assert_eq!(grants["states"]["clipboard"], "denied");
        for id in ["c1", "c2"] {
            let v = seen.iter().find(|v| v["id"] == id).expect("result");
            assert_eq!(error_code(v), "not_granted");
        }
        assert_eq!(r.fake.asks.load(Ordering::SeqCst), 1);
        assert_eq!(r.fake.grant("clipboard"), None, "a refusal lasts only while the window is open");
    }

    #[test]
    fn invalid_args_are_refused_before_asking() {
        let r = rig(&["clipboard"], Fake::new(true, &[]));
        page(&r, r#"{"type":"invoke","v":1,"id":"c1","method":"clipboard.write","args":{}}"#);
        assert_eq!(error_code(&next(&r)), "invalid_args");
        page(&r, r#"{"type":"invoke","v":1,"id":"c2","method":"clipboard.read","args":"text"}"#);
        assert_eq!(error_code(&next(&r)), "invalid_args");
        assert_eq!(r.fake.asks.load(Ordering::SeqCst), 0);
    }

    #[test]
    fn module_error_is_returned_with_its_code() {
        let mut fake = Fake::new(true, &[("clipboard", Grant::Granted)]);
        fake.run = |_, _| Err(BridgeError::new("unavailable", "no clipboard here"));
        let r = rig(&["clipboard"], fake);
        page(&r, r#"{"type":"invoke","v":1,"id":"c1","method":"clipboard.read","args":{}}"#);
        let v = next(&r);
        assert_eq!(error_code(&v), "unavailable");
        assert_eq!(v["error"]["message"], "no clipboard here");
        assert_eq!(*lock(&r.fake.logs), vec!["clipboard clipboard.read unavailable".to_string()]);
    }

    #[test]
    fn module_panic_becomes_failed_and_later_calls_still_work() {
        let mut fake = Fake::new(true, &[("clipboard", Grant::Granted), ("files", Grant::Granted)]);
        fake.run = |method, _| {
            if method == "files.read" {
                panic!("module bug");
            }
            Ok(json!(method))
        };
        let r = rig(&["clipboard", "files"], fake);
        page(&r, r#"{"type":"invoke","v":1,"id":"f1","method":"files.read","args":{}}"#);
        assert_eq!(error_code(&next(&r)), "failed");
        page(&r, r#"{"type":"invoke","v":1,"id":"c1","method":"clipboard.read","args":{}}"#);
        assert_eq!(next(&r), json!({"type":"result","v":1,"id":"c1","ok":true,"value":"clipboard.read"}));
    }

    #[test]
    fn close_stops_replies() {
        let r = rig(&["clipboard"], Fake::new(true, &[("clipboard", Grant::Granted)]));
        r.session.close();
        page(&r, r#"{"type":"hello","v":1}"#);
        page(&r, r#"{"type":"ping","id":"p"}"#);
        page(&r, r#"{"type":"invoke","v":1,"id":"c1","method":"clipboard.read","args":{}}"#);
        silent(&r);
        assert!(lock(&r.fake.logs).is_empty(), "a closed session runs nothing");
    }

    #[test]
    fn events_need_the_grant_and_a_listener_and_some_wait_for_one() {
        let r = rig(&["clipboard", "camera"], Fake::new(true, &[("camera", Grant::Granted)]));
        page(&r, r#"{"type":"subscribe","id":"1","event":"clipboard.changed"}"#);
        r.session.emit("clipboard.changed", json!({ "text": "a" }));
        r.session.emit("no.such", json!({}));
        silent(&r);
        lock(&r.fake.grants).insert("clipboard".into(), Grant::Granted);
        r.session.emit("clipboard.changed", json!({ "text": "b" }));
        assert_eq!(next(&r)["payload"]["text"], "b");
        r.session.emit("alarms.fired", json!({ "id": "x" }));
        silent(&r);
        page(&r, r#"{"type":"subscribe","id":"2","event":"alarms.fired"}"#);
        assert_eq!(next(&r), json!({ "type": "event", "v": 1, "name": "alarms.fired", "payload": { "id": "x" } }));
        r.session.close();
        r.session.emit("clipboard.changed", json!({ "text": "c" }));
        silent(&r);
    }

    #[test]
    fn only_agent_apps_keep_a_log() {
        let dir = tempfile::tempdir().unwrap();
        assert!(log_for(&app(&[]), dir.path()).is_none(), "an installed website is never recorded");
        assert!(log_for(&local_app(), dir.path()).is_some());
    }

    #[test]
    fn the_page_logs_only_its_own_errors_and_warnings() {
        let dir = tempfile::tempdir().unwrap();
        let r = local_rig(dir.path(), Fake::new(true, &[]));
        let post = |raw: &str, origin: &str, main: bool| r.session.on_message(raw, &from(origin, main));
        let me = "barebone-app://notes";
        post(r#"{"type":"log","level":"error","message":"boom","url":"barebone-app://notes/main.js","line":3}"#, me, true);
        post(r#"{"type":"log","level":"log","message":"hello"}"#, me, true);
        post(r#"{"type":"log","level":"info","message":"info"}"#, me, true);
        post(r#"{"type":"log","level":"warn","message":"from a frame"}"#, me, false);
        post(r#"{"type":"log","level":"warn","message":"other origin"}"#, "https://app.example", true);
        post(r#"{"type":"log","level":"warn","message":"far","url":"https://cdn.example/x.js"}"#, me, true);
        post(r#"{"type":"log","level":"warn","message":"no line","line":0}"#, me, true);
        let v = logged(&r, dir.path());
        let entries = v["entries"].as_array().unwrap();
        let messages: Vec<&str> = entries.iter().map(|e| e["message"].as_str().unwrap()).collect();
        assert_eq!(messages, ["boom", "far", "no line"]);
        assert_eq!(entries[0]["level"], "error");
        assert_eq!(entries[0]["source"], "console");
        assert_eq!(entries[0]["url"], "main.js");
        assert_eq!(entries[0]["line"], 3);
        assert_eq!(entries[1]["url"], "https://cdn.example/x.js");
        assert!(entries[1].get("line").is_none());
        assert!(entries[2].get("line").is_none());
    }

    #[test]
    fn a_failed_call_is_logged_by_method_and_code_never_with_its_arguments() {
        let dir = tempfile::tempdir().unwrap();
        let mut fake = Fake::new(true, &[("clipboard", Grant::Granted)]);
        fake.run = |method, _| match method {
            "clipboard.read" => Err(BridgeError::new("unavailable", "no clipboard here")),
            "clipboard.write" => Err(BridgeError::new("failed", "disk full")),
            _ => Err(BridgeError::new("cancelled", "closed")),
        };
        let r = local_rig(dir.path(), fake);
        let me = "barebone-app://notes";
        let call = |raw: &str| r.session.on_message(raw, &from(me, true));
        call(r#"{"type":"invoke","v":1,"id":"c1","method":"clipboard.read","args":{"secret":"hunter2"}}"#);
        assert_eq!(error_code(&next(&r)), "unavailable");
        call(r#"{"type":"invoke","v":1,"id":"c2","method":"clipboard.write","args":{"text":"hunter2"}}"#);
        assert_eq!(error_code(&next(&r)), "failed");
        // Refused before the module runs: recorded too.
        call(r#"{"type":"invoke","v":1,"id":"c3","method":"clipboard.write","args":{}}"#);
        assert_eq!(error_code(&next(&r)), "invalid_args");
        // Not declared by the app: refused, and recorded as a refusal.
        call(r#"{"type":"invoke","v":1,"id":"c4","method":"files.read","args":{}}"#);
        assert_eq!(error_code(&next(&r)), "not_granted");
        let v = logged(&r, dir.path());
        let entries = v["entries"].as_array().unwrap();
        assert_eq!(entries.len(), 4, "{v}");
        assert_eq!(entries[3]["message"], "files.read: not_granted files is not declared");
        assert_eq!(entries[3]["level"], "warn");
        assert_eq!(entries[0]["message"], "clipboard.read: unavailable no clipboard here");
        assert_eq!(entries[0]["level"], "warn");
        assert_eq!(entries[1]["message"], "clipboard.write: failed disk full");
        assert_eq!(entries[1]["level"], "error");
        assert_eq!(entries[2]["message"], "clipboard.write: invalid_args text is required");
        assert!(!v.to_string().contains("hunter2"));
        assert!(entries.iter().all(|e| e["source"] == "bridge"));
    }

    #[test]
    fn a_declined_confirm_sheet_is_not_an_error() {
        let dir = tempfile::tempdir().unwrap();
        let mut fake = Fake::new(true, &[("clipboard", Grant::Granted)]);
        fake.run = |_, _| Err(BridgeError::new("denied", USER_DENIED));
        let r = local_rig(dir.path(), fake);
        r.session.on_message(r#"{"type":"invoke","v":1,"id":"c1","method":"clipboard.read","args":{}}"#, &from("barebone-app://notes", true));
        assert_eq!(error_code(&next(&r)), "denied");
        assert!(logged(&r, dir.path())["entries"].as_array().unwrap().is_empty());
    }

    #[test]
    fn a_crash_is_logged_and_clearing_forgets_it_for_good() {
        let dir = tempfile::tempdir().unwrap();
        let r = local_rig(dir.path(), Fake::new(true, &[]));
        r.session.crashed();
        let v = logged(&r, dir.path());
        assert_eq!(v["entries"][0]["source"], "crash");
        assert_eq!(v["entries"][0]["level"], "error");
        assert_eq!(v["entries"][0]["message"], "the page's process crashed");

        let r = local_rig(dir.path(), Fake::new(true, &[]));
        r.session.crashed();
        r.session.clear_log();
        assert!(logged(&r, dir.path())["entries"].as_array().unwrap().is_empty());
    }
}
