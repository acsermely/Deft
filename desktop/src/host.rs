//! The service: event loop, one window and webview per open app, and the single-instance socket.
mod net;
mod web;

use crate::{
    bridge::{Session, Shared},
    catalog::Catalog,
    modules::Modules,
    registry::{self, Registry},
    store::Store,
    types::{App, Ui},
    ui::{dialogs, Tray, TrayAction},
};
use serde_json::Value;
use std::{
    collections::HashMap,
    fs::{self, File, TryLockError},
    os::unix::fs::PermissionsExt,
    os::unix::net::UnixListener,
    path::PathBuf,
    sync::{mpsc, Arc},
    thread,
    time::Duration,
};
use tao::{
    dpi::LogicalSize,
    event::{Event, StartCause, WindowEvent},
    event_loop::{ControlFlow, EventLoopBuilder, EventLoopProxy, EventLoopWindowTarget},
    platform::macos::{ActivationPolicy, EventLoopWindowTargetExtMacOS},
    window::{Window, WindowBuilder, WindowId},
};
use wry::WebView;

/// What the command line asks for.
#[derive(Clone, Debug, PartialEq, serde::Serialize, serde::Deserialize)]
#[serde(tag = "cmd", rename_all = "lowercase")]
pub enum Command {
    /// Just run the service.
    Start,
    /// Install the website after asking, then open it.
    Install { url: String },
    /// Open an installed app by id or name.
    Open { app: String },
}

/// Everything the event loop reacts to. Worker threads and the socket send these through the proxy.
pub(crate) enum UserEvent {
    /// A command from the socket; the answer goes back on the channel.
    Command(Command, mpsc::Sender<Result<(), String>>),
    /// A job for the main thread (dialogs, AppKit). It answers through its own channel.
    Main(Box<dyn FnOnce() + Send>),
    /// An app that was fetched and approved, ready to save and open.
    Installed(App),
    /// A reply for the page of app `app` (its id).
    Reply { app: String, value: Value },
    /// A new window of app `app` asked for a link that stays in the app.
    Navigate { app: String, url: String },
    Tray(TrayAction),
}

/// Hands `command` to the running service if there is one; otherwise becomes the service. Never returns then.
pub fn run(data_dir: PathBuf, command: Command) -> Result<(), String> {
    let sock = data_dir.join("service.sock");
    if let Some(answer) = net::send(&sock, &command) {
        return answer;
    }
    let lock = File::options()
        .create(true)
        .write(true)
        .truncate(false)
        .open(data_dir.join("service.lock"))
        .map_err(|e| format!("lock file: {e}"))?;
    match lock.try_lock() {
        Ok(()) => {}
        Err(TryLockError::WouldBlock) => {
            // Another start is becoming the service: wait for its socket instead.
            for _ in 0..50 {
                thread::sleep(Duration::from_millis(100));
                if let Some(answer) = net::send(&sock, &command) {
                    return answer;
                }
            }
            return Err("Barebone is starting elsewhere; try again".into());
        }
        Err(TryLockError::Error(e)) => return Err(format!("lock file: {e}")),
    }

    let _ = fs::remove_file(&sock);
    let listener = UnixListener::bind(&sock).map_err(|e| format!("socket: {e}"))?;
    fs::set_permissions(&sock, fs::Permissions::from_mode(0o600)).map_err(|e| format!("socket: {e}"))?;

    let event_loop = EventLoopBuilder::<UserEvent>::with_user_event().build();
    let proxy = event_loop.create_proxy();
    let shared = Arc::new(Shared {
        catalog: Catalog::builtin(),
        store: Store::open(data_dir.clone())?,
        modules: Modules::default(),
        ui: Arc::new(MainUi { proxy: proxy.clone() }),
    });
    let registry = Registry::open(data_dir)?;
    let listener_proxy = proxy.clone();
    thread::spawn(move || net::serve(listener, listener_proxy));

    let mut service = Service {
        proxy,
        shared,
        registry,
        tray: None,
        open: HashMap::new(),
        windows: HashMap::new(),
        initial: Some(command),
        _lock: lock,
    };
    event_loop.run(move |event, target, flow| service.handle(event, target, flow))
}

/// The `Ui` the bridge calls from its worker threads. Each call runs on the main thread and waits for the answer.
struct MainUi {
    proxy: EventLoopProxy<UserEvent>,
}

impl MainUi {
    /// Runs `job` on the main thread. If the loop is gone, the answer is `fallback`.
    fn ask<T: Send + 'static>(&self, fallback: T, job: impl FnOnce() -> T + Send + 'static) -> T {
        let (tx, rx) = mpsc::channel();
        let sent = self.proxy.send_event(UserEvent::Main(Box::new(move || {
            let _ = tx.send(job());
        })));
        if sent.is_err() {
            return fallback;
        }
        rx.recv().unwrap_or(fallback)
    }
}

impl Ui for MainUi {
    fn ask_grant(&self, app: &App, capability: &str, summary: &str, reason: &str) -> bool {
        let (app, capability, summary, reason) =
            (app.clone(), capability.to_string(), summary.to_string(), reason.to_string());
        self.ask(false, move || dialogs::grant(&app, &capability, &summary, &reason))
    }

    fn ask_install(&self, app: &App) -> bool {
        let app = app.clone();
        self.ask(false, move || dialogs::install(&app))
    }

    fn pick_folder(&self, app: &App) -> Option<PathBuf> {
        let app = app.clone();
        self.ask(None, move || dialogs::pick_folder(&app))
    }

    fn save_file(&self, app: &App, name: &str) -> Option<PathBuf> {
        let (app, name) = (app.clone(), name.to_string());
        self.ask(None, move || dialogs::save_file(&app, &name))
    }

    fn on_main(&self, job: Box<dyn FnOnce() + Send>) {
        let (tx, rx) = mpsc::channel();
        let sent = self.proxy.send_event(UserEvent::Main(Box::new(move || {
            job();
            let _ = tx.send(());
        })));
        if sent.is_ok() {
            let _ = rx.recv();
        }
    }
}

/// One open app: its window, its webview (dropped before the window) and its session.
struct Open {
    app: App,
    session: Arc<Session>,
    webview: WebView,
    _delegates: web::Delegates,
    window: Window,
}

/// Main-thread state. Only the event loop touches it.
struct Service {
    proxy: EventLoopProxy<UserEvent>,
    shared: Arc<Shared>,
    registry: Registry,
    tray: Option<Tray>,
    /// Open apps by id.
    open: HashMap<String, Open>,
    /// Window id to app id, for close requests.
    windows: HashMap<WindowId, String>,
    /// The command this process was started with; runs once the loop is up.
    initial: Option<Command>,
    /// Held for the life of the process: keeps the single-instance lock.
    _lock: File,
}

impl Service {
    fn handle(&mut self, event: Event<'_, UserEvent>, target: &EventLoopWindowTarget<UserEvent>, flow: &mut ControlFlow) {
        *flow = ControlFlow::Wait;
        match event {
            Event::NewEvents(StartCause::Init) => self.start(target),
            Event::WindowEvent { event: WindowEvent::CloseRequested, window_id, .. } => {
                if let Some(app) = self.windows.get(&window_id).cloned() {
                    self.close_app(&app);
                }
                self.maybe_accessory(target);
            }
            Event::UserEvent(event) => self.user_event(event, target, flow),
            _ => {}
        }
    }

    fn start(&mut self, target: &EventLoopWindowTarget<UserEvent>) {
        // No window yet: stay out of the Dock until an app opens.
        target.set_activation_policy_at_runtime(ActivationPolicy::Accessory);
        let proxy = self.proxy.clone();
        let on_action = Box::new(move |action: TrayAction| {
            let _ = proxy.send_event(UserEvent::Tray(action));
        });
        match Tray::new(&self.registry.list(), on_action) {
            Ok(tray) => self.tray = Some(tray),
            Err(e) => dialogs::error("Menu bar", &e),
        }
        if let Some(command) = self.initial.take() {
            if let Err(e) = self.command(command, target) {
                dialogs::error("Barebone", &e);
            }
        }
    }

    fn user_event(&mut self, event: UserEvent, target: &EventLoopWindowTarget<UserEvent>, flow: &mut ControlFlow) {
        match event {
            UserEvent::Command(command, answer) => {
                let _ = answer.send(self.command(command, target));
            }
            UserEvent::Main(job) => job(),
            UserEvent::Installed(app) => self.save_and_open(app, target),
            UserEvent::Reply { app, value } => self.reply(&app, &value),
            UserEvent::Navigate { app, url } => {
                if let Some(open) = self.open.get(&app) {
                    let _ = open.webview.load_url(&url);
                }
            }
            UserEvent::Tray(action) => self.tray_action(action, target, flow),
        }
    }

    fn command(&mut self, command: Command, target: &EventLoopWindowTarget<UserEvent>) -> Result<(), String> {
        match command {
            Command::Start => Ok(()),
            Command::Install { url } => {
                self.install(url);
                Ok(())
            }
            Command::Open { app } => {
                let app = self.find(&app).ok_or_else(|| format!("No installed app called {app}"))?;
                self.open_app(app, target)
            }
        }
    }

    fn find(&self, key: &str) -> Option<App> {
        self.registry.get(key).or_else(|| {
            self.registry.list().into_iter().find(|app| app.name.eq_ignore_ascii_case(key))
        })
    }

    fn open_app(&mut self, app: App, target: &EventLoopWindowTarget<UserEvent>) -> Result<(), String> {
        if let Some(open) = self.open.get(&app.id) {
            open.window.set_minimized(false);
            open.window.set_focus();
            return Ok(());
        }
        let window = WindowBuilder::new()
            .with_title(&app.name)
            .with_inner_size(LogicalSize::new(1000.0, 720.0))
            .build(target)
            .map_err(|e| e.to_string())?;
        let session = Session::new(app.clone(), self.shared.clone(), self.reply_to(&app.id));
        let (webview, delegates) = match web::build(&window, &app, session.clone(), self.proxy.clone()) {
            Ok(built) => built,
            Err(e) => {
                session.close();
                return Err(e);
            }
        };
        // Only now the page: the bridge must already be in place.
        if let Err(e) = webview.load_url(&app.start_url) {
            session.close();
            web::detach(&webview);
            return Err(e.to_string());
        }
        target.set_activation_policy_at_runtime(ActivationPolicy::Regular);
        window.set_focus();
        self.windows.insert(window.id(), app.id.clone());
        self.open.insert(app.id.clone(), Open { app, session, webview, _delegates: delegates, window });
        Ok(())
    }

    /// Closes one app's window and session. Returns whether it was open.
    fn close_app(&mut self, id: &str) -> bool {
        let Some(open) = self.open.remove(id) else { return false };
        self.windows.remove(&open.window.id());
        open.session.close();
        web::detach(&open.webview);
        true
    }

    fn maybe_accessory(&self, target: &EventLoopWindowTarget<UserEvent>) {
        if self.open.is_empty() {
            target.set_activation_policy_at_runtime(ActivationPolicy::Accessory);
        }
    }

    fn reply_to(&self, app_id: &str) -> Arc<dyn Fn(Value) + Send + Sync> {
        let proxy = self.proxy.clone();
        let app = app_id.to_string();
        Arc::new(move |value| {
            let _ = proxy.send_event(UserEvent::Reply { app: app.clone(), value });
        })
    }

    fn reply(&self, app_id: &str, value: &Value) {
        let Some(open) = self.open.get(app_id) else { return };
        // Only a page of the app's own origin hears the reply.
        let current = open.webview.url().unwrap_or_default();
        if web::url_origin(&current).as_deref() == Some(open.app.origin.as_str()) {
            web::run_script(&open.webview, &web::deliver_script(value));
        }
    }

    /// Fetches the address on a worker thread, asks, and hands an approved app back to the loop.
    fn install(&self, address: String) {
        let shared = self.shared.clone();
        let proxy = self.proxy.clone();
        thread::spawn(move || {
            let app = match registry::fetch_app(&address, &shared.catalog) {
                Ok(app) => app,
                Err(e) => return post(&proxy, move || dialogs::error("Could not install", &e)),
            };
            if shared.ui.ask_install(&app) {
                let _ = proxy.send_event(UserEvent::Installed(app));
            }
        });
    }

    fn save_and_open(&mut self, app: App, target: &EventLoopWindowTarget<UserEvent>) {
        if let Err(e) = self.registry.save(app.clone()) {
            return dialogs::error("Could not install", &e);
        }
        self.refresh_tray();
        if let Err(e) = self.open_app(app, target) {
            dialogs::error("Could not open", &e);
        }
    }

    fn uninstall(&mut self, id: &str, target: &EventLoopWindowTarget<UserEvent>) {
        self.close_app(id);
        if let Err(e) = self.registry.remove(id) {
            dialogs::error("Could not uninstall", &e);
        }
        if let Err(e) = self.shared.store.forget(id) {
            dialogs::error("Could not uninstall", &e);
        }
        self.refresh_tray();
        self.maybe_accessory(target);
    }

    fn tray_action(&mut self, action: TrayAction, target: &EventLoopWindowTarget<UserEvent>, flow: &mut ControlFlow) {
        match action {
            TrayAction::Open(id) => {
                if let Some(app) = self.registry.get(&id) {
                    if let Err(e) = self.open_app(app, target) {
                        dialogs::error("Could not open", &e);
                    }
                }
            }
            TrayAction::Uninstall(id) => self.uninstall(&id, target),
            TrayAction::Install => {
                if let Some(address) = dialogs::address() {
                    self.install(address);
                }
            }
            TrayAction::Quit => {
                let ids: Vec<String> = self.open.keys().cloned().collect();
                for id in ids {
                    self.close_app(&id);
                }
                *flow = ControlFlow::Exit;
            }
        }
    }

    fn refresh_tray(&self) {
        if let Some(tray) = &self.tray {
            tray.set_apps(&self.registry.list());
        }
    }
}

/// Runs `job` on the main thread without waiting.
fn post(proxy: &EventLoopProxy<UserEvent>, job: impl FnOnce() + Send + 'static) {
    let _ = proxy.send_event(UserEvent::Main(Box::new(job)));
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn command_json() {
        let start = serde_json::to_string(&Command::Start).unwrap();
        assert_eq!(start, r#"{"cmd":"start"}"#);
        let install = serde_json::to_string(&Command::Install { url: "https://a.com/".into() }).unwrap();
        assert_eq!(install, r#"{"cmd":"install","url":"https://a.com/"}"#);
        let open: Command = serde_json::from_str(r#"{"cmd":"open","app":"Notes"}"#).unwrap();
        assert_eq!(open, Command::Open { app: "Notes".into() });
        assert!(serde_json::from_str::<Command>(r#"{"cmd":"quit"}"#).is_err());
    }
}
