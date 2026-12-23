//! The event loop of both kinds of process. Barebone.app is the service: menu bar item, installing, uninstalling, and the
//! single-instance socket. Each web app is a process of its own, started from its own bundle ([`crate::launchers`]),
//! with one window, its webview and its bridge. Without Barebone.app (`cargo run`) the service opens the windows itself.
mod net;
mod web;

use crate::{
    bridge::{self, Session, Shared},
    catalog::Catalog,
    events,
    launchers::{self, Launchers},
    local,
    modules::{self, Modules, Rate},
    registry::{self, Registry},
    store::{Grant, Store},
    types::{App, Declared, Ui, WindowJob},
    ui::{self, dialogs, AppMenu, Tray, TrayAction},
};
use serde_json::Value;
use std::{
    collections::HashMap,
    sync::Mutex,
    fs::{self, File, TryLockError},
    os::unix::fs::PermissionsExt,
    os::unix::net::UnixListener,
    path::PathBuf,
    sync::{mpsc, Arc},
    thread,
    time::{Duration, Instant},
};
use tao::{
    dpi::{LogicalSize, PhysicalPosition, PhysicalSize},
    event::{Event, StartCause, WindowEvent},
    event_loop::{ControlFlow, EventLoopBuilder, EventLoopProxy, EventLoopWindowTarget},
    platform::macos::{ActivationPolicy, EventLoopWindowTargetExtMacOS},
    window::{Window, WindowBuilder, WindowId},
};
use wry::WebView;

/// The sample apps' store, as on Android (SetupSteps.STORE_ORIGIN).
const STORE: &str = "https://store.app.acsermely.hu/";

/// What the command line asks for.
#[derive(Clone, Debug, PartialEq, serde::Serialize, serde::Deserialize)]
#[serde(tag = "cmd", rename_all = "lowercase")]
pub enum Command {
    /// Just run the service.
    Start,
    /// Install the website after asking, then open it.
    Install { url: String },
    /// The files of an Agent-made app changed: read its manifest again.
    Applied { slug: String },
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
    /// An event for the page of app `app` (its id).
    Emit { app: String, event: String, payload: Value },
    /// Something for app `app`'s window to do; the answer goes back on the channel.
    Window { app: String, job: WindowJob, answer: mpsc::Sender<bool> },
    /// Show app `app` at this address, if it is one of its own.
    OpenAt { app: String, url: String },
    /// The files of the Agent-made app `app` (its id) changed.
    Changed(String),
    /// A new window of app `app` asked for a link that stays in the app.
    Navigate { app: String, url: String },
    /// A link that leaves app `app`; `clicked` = a link was followed (WebKit counts a script's `a.click()` too).
    Link { app: String, url: String, clicked: bool },
    /// Bring app `app` (its id) to the front.
    Focus(String),
    Tray(TrayAction),
}

/// When the user last clicked or typed in each open app.
#[derive(Default)]
struct Taps {
    /// Window number to app id.
    windows: Mutex<HashMap<isize, String>>,
    last: Mutex<HashMap<String, Instant>>,
}

impl Taps {
    fn window(&self, number: isize) {
        if let Some(app) = self.windows.lock().unwrap().get(&number) {
            self.app(app);
        }
    }

    fn app(&self, id: &str) {
        self.last.lock().unwrap().insert(id.into(), Instant::now());
    }
}

/// Hands `command` to the running service if there is one; otherwise becomes the service. Never returns then.
pub fn run(data_dir: PathBuf, command: Command) -> Result<(), String> {
    // macOS runs a bundle once, so a web app's process needs no lock or socket.
    if let Some(app) = launchers::own_app() {
        return serve(data_dir, Command::Open { app: app.clone() }, Some(app), None);
    }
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

    serve(data_dir, command, None, Some((lock, listener)))
}

/// Runs the event loop: for the web app `own`, or else as the service. Never returns once the loop runs.
fn serve(
    data_dir: PathBuf,
    command: Command,
    own: Option<String>,
    single: Option<(File, UnixListener)>,
) -> Result<(), String> {
    let event_loop = EventLoopBuilder::<UserEvent>::with_user_event().build();
    let proxy = event_loop.create_proxy();
    let events = proxy.clone();
    events::connect(move |app, message| {
        let app = app.to_string();
        let _ = events.send_event(match message {
            events::Message::Event { name, payload } => UserEvent::Emit { app, event: name, payload },
            events::Message::Open(url) => UserEvent::OpenAt { app, url },
        });
    });
    let taps = Arc::new(Taps::default());
    let registry = Arc::new(Registry::open(data_dir.clone())?);
    let dir = data_dir.clone();
    let shared = Arc::new(Shared {
        catalog: Catalog::builtin(),
        store: Store::open(data_dir)?,
        modules: Modules { registry: registry.clone() },
        ui: Arc::new(MainUi { proxy: proxy.clone(), taps: taps.clone(), data_dir: dir.clone() }),
    });
    let lock = single.map(|(lock, listener)| {
        let proxy = proxy.clone();
        thread::spawn(move || net::serve(listener, proxy));
        lock
    });

    let mut service = Service {
        proxy,
        shared,
        registry,
        taps,
        tap_watch: None,
        tray: None,
        app_menu: None,
        launchers: Launchers::new(),
        data_dir: dir,
        own,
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
    taps: Arc<Taps>,
    data_dir: PathBuf,
}

impl MainUi {
    /// Has the service (this process or another) do `command`, starting it when it does not run.
    fn service(&self, command: Command) -> Result<(), String> {
        let sock = self.data_dir.join("service.sock");
        if let Some(answer) = net::send(&sock, &command) {
            return answer;
        }
        launchers::open_barebone(None)?;
        for _ in 0..50 {
            thread::sleep(Duration::from_millis(100));
            if let Some(answer) = net::send(&sock, &command) {
                return answer;
            }
        }
        Err("Barebone did not start".into())
    }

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
        let id = app.id.clone();
        let allowed = self.ask(false, move || dialogs::grant(&app, &capability, &summary, &reason));
        // Allow is a click for the call that asked: the one in the page is too old by the time the user has read this.
        if allowed {
            self.taps.app(&id);
        }
        allowed
    }

    fn confirm(&self, app: &App, question: &str, action: &str) -> bool {
        let (app, question, action) = (app.clone(), question.to_string(), action.to_string());
        self.ask(false, move || dialogs::confirm(&app, &question, &action))
    }

    fn last_tap(&self, app: &App) -> Option<Instant> {
        self.taps.last.lock().unwrap().get(&app.id).copied()
    }

    fn window(&self, app: &App, job: WindowJob) -> bool {
        let (answer, rx) = mpsc::channel();
        let sent = self.proxy.send_event(UserEvent::Window { app: app.id.clone(), job, answer });
        sent.is_ok() && rx.recv().unwrap_or(false)
    }

    fn applied(&self, slug: &str) -> Result<(), String> {
        self.service(Command::Applied { slug: slug.into() })
    }

    fn open_app(&self, id: &str) -> Result<(), String> {
        self.service(Command::Open { app: id.into() })
    }

    fn focus(&self, app: &App) {
        let _ = self.proxy.send_event(UserEvent::Focus(app.id.clone()));
    }

    fn ask_install(&self, app: &App) -> bool {
        let app = app.clone();
        self.ask(false, move || dialogs::install(&app))
    }

    fn pick_folder(&self, app: &App) -> Option<PathBuf> {
        let app = app.clone();
        self.ask(None, move || dialogs::pick_folder(&app))
    }

    fn pick_file(&self, app: &App, extensions: Vec<&'static str>) -> Option<PathBuf> {
        let app = app.clone();
        self.ask(None, move || dialogs::pick_file(&app, &extensions))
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
    /// Set while the page goes on with its window closed: keeps macOS from slowing the process down.
    kept: Option<objc2::rc::Retained<objc2::runtime::ProtocolObject<dyn objc2_foundation::NSObjectProtocol>>>,
    /// The size and place to go back to from the small window, and whether the user has left the small one since.
    small: Option<(PhysicalSize<u32>, PhysicalPosition<i32>, bool)>,
}

impl Open {
    fn show(&self) {
        self.window.set_visible(true);
        self.window.set_minimized(false);
        self.window.set_focus();
    }

    fn front(&self) -> bool {
        self.window.is_visible() && self.window.is_focused()
    }

    fn window_job(&mut self, job: WindowJob) -> bool {
        match job {
            WindowJob::IsFront => return self.front(),
            WindowJob::Print => return self.webview.print().is_ok(),
            WindowJob::KeepRunning(on) => {
                let info = objc2_foundation::NSProcessInfo::processInfo();
                if let Some(token) = self.kept.take() {
                    unsafe { info.endActivity(&token) };
                }
                if on {
                    let options = objc2_foundation::NSActivityOptions::UserInitiatedAllowingIdleSystemSleep;
                    let why = objc2_foundation::ns_string!("The app keeps running with its window closed");
                    self.kept = Some(info.beginActivityWithOptions_reason(options, why));
                }
                web::keep_running(&self.webview, on);
            }
            WindowJob::Pip(aspect) => {
                if self.small.is_none() {
                    let place = self.window.outer_position().unwrap_or_default();
                    self.small = Some((self.window.inner_size(), place, false));
                }
                // About a tenth of a laptop's screen, whatever the shape.
                let height = (120_000.0 / aspect).sqrt().round();
                let size = LogicalSize::new((height * aspect).round(), height);
                self.window.set_inner_size(size);
                self.window.set_always_on_top(true);
                self.window.set_visible_on_all_workspaces(true);
                if let Some(screen) = self.window.current_monitor() {
                    let scale = screen.scale_factor();
                    let (at, all, own) = (screen.position(), screen.size(), self.window.outer_size());
                    let gap = (24.0 * scale) as i32;
                    self.window.set_outer_position(PhysicalPosition::new(
                        at.x + all.width as i32 - own.width as i32 - gap,
                        at.y + all.height as i32 - own.height as i32 - gap,
                    ));
                }
                self.session.emit("pip.changed", serde_json::json!({ "inPip": true }));
            }
        }
        true
    }

    /// The user went to the window or left it. Coming back to the small one makes it a normal window again, like a tap
    /// on Android.
    fn focused(&mut self, now: bool) {
        self.session.emit("foreground.visibility", serde_json::json!({ "visible": now }));
        match &mut self.small {
            Some((_, _, left)) if !now => *left = true,
            Some((size, place, true)) => {
                self.window.set_always_on_top(false);
                self.window.set_visible_on_all_workspaces(false);
                self.window.set_inner_size(*size);
                self.window.set_outer_position(*place);
                self.small = None;
                self.session.emit("pip.changed", serde_json::json!({ "inPip": false }));
            }
            _ => {}
        }
    }
}

/// Main-thread state. Only the event loop touches it.
struct Service {
    proxy: EventLoopProxy<UserEvent>,
    shared: Arc<Shared>,
    registry: Arc<Registry>,
    taps: Arc<Taps>,
    /// Keeps the click watcher alive.
    tap_watch: Option<objc2::rc::Retained<objc2::runtime::AnyObject>>,
    tray: Option<Tray>,
    /// The menus at the top of the screen.
    app_menu: Option<AppMenu>,
    /// The web apps' own Mac apps. None in one of them, and without Barebone.app.
    launchers: Option<Arc<Launchers>>,
    data_dir: PathBuf,
    /// The web app (its id) this process is; None = the service.
    own: Option<String>,
    /// Open apps by id.
    open: HashMap<String, Open>,
    /// Window id to app id, for close requests.
    windows: HashMap<WindowId, String>,
    /// The command this process was started with; runs once the loop is up.
    initial: Option<Command>,
    /// Held for the life of the service: keeps the single-instance lock.
    _lock: Option<File>,
}

impl Service {
    fn handle(&mut self, event: Event<'_, UserEvent>, target: &EventLoopWindowTarget<UserEvent>, flow: &mut ControlFlow) {
        *flow = ControlFlow::Wait;
        match event {
            Event::NewEvents(StartCause::Init) => self.start(target),
            Event::WindowEvent { event: WindowEvent::CloseRequested, window_id, .. } => {
                if let Some(app) = self.windows.get(&window_id).cloned() {
                    if let Some(open) = self.open.get(&app).filter(|open| open.kept.is_some()) {
                        open.window.set_visible(false);
                        return;
                    }
                    self.close_app(&app);
                }
                self.closed(target, flow);
            }
            Event::WindowEvent { event: WindowEvent::Focused(now), window_id, .. } => {
                let app = self.windows.get(&window_id).cloned();
                if let Some(open) = app.and_then(|app| self.open.get_mut(&app)) {
                    open.focused(now);
                }
            }
            // A click on the Dock icon, or opened again from Spotlight.
            Event::Reopen { .. } => {
                self.open.values().for_each(Open::show);
            }
            // A browser's `barebone://install` link (Info.plist claims the scheme). The install sheet still asks.
            Event::Opened { urls } => {
                for url in urls {
                    match registry::install_link(url.as_str()) {
                        Some(Ok(address)) => self.install(address),
                        Some(Err(e)) => dialogs::error("Could not install", &e),
                        None => {}
                    }
                }
            }
            Event::UserEvent(event) => self.user_event(event, target, flow),
            _ => {}
        }
    }

    fn start(&mut self, target: &EventLoopWindowTarget<UserEvent>) {
        let taps = self.taps.clone();
        self.tap_watch = web::watch_taps(move |window| taps.window(window));
        let proxy = self.proxy.clone();
        ui::on_action(move |action| {
            let _ = proxy.send_event(UserEvent::Tray(action));
        });
        if self.own.is_none() {
            // The service stays out of the Dock.
            target.set_activation_policy_at_runtime(ActivationPolicy::Accessory);
            match Tray::new(&self.registry.list()) {
                Ok(tray) => self.tray = Some(tray),
                Err(e) => dialogs::error("Menu bar", &e),
            }
            self.update_launchers();
        }
        match AppMenu::new() {
            Ok(menu) => self.app_menu = Some(menu),
            Err(e) => dialogs::error("Menus", &e),
        }
        modules::notifications::start();
        if let Some(command) = self.initial.take() {
            if let Err(e) = self.command(command, target) {
                dialogs::error("Barebone", &e);
                if self.own.is_some() {
                    let _ = self.proxy.send_event(UserEvent::Tray(TrayAction::Quit));
                }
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
            UserEvent::Emit { app, event, payload } => {
                if let Some(open) = self.open.get(&app) {
                    open.session.emit(&event, payload);
                }
            }
            UserEvent::Window { app, job, answer } => {
                let _ = answer.send(self.open.get_mut(&app).is_some_and(|open| open.window_job(job)));
            }
            UserEvent::OpenAt { app, url } => {
                if let Some(open) = self.open.get(&app) {
                    open.show();
                    let to = url::Url::parse(&open.app.start_url).and_then(|start| start.join(&url));
                    if let Some(to) = to.ok().filter(|to| local::origin(to) == open.app.origin) {
                        let _ = open.webview.load_url(to.as_str());
                    }
                }
            }
            UserEvent::Changed(id) => {
                let Some(open) = self.open.get(&id) else { return };
                match self.registry.get(&id).filter(|now| *now != open.app) {
                    None => web::reload(&open.webview),
                    // Another name or other capabilities: those belong to the window and its session.
                    Some(app) => {
                        self.close_app(&id);
                        if let Err(e) = self.open_app(app, target) {
                            dialogs::error("Could not open", &e);
                        }
                    }
                }
            }
            UserEvent::Navigate { app, url } => {
                if let Some(open) = self.open.get(&app) {
                    let _ = open.webview.load_url(&url);
                }
            }
            UserEvent::Link { app, url, clicked } => self.link(&app, url, clicked, target),
            UserEvent::Focus(app) => {
                if let Some(open) = self.open.get(&app) {
                    open.show();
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
            Command::Applied { slug } => {
                let slug = local::slug(&slug)?;
                let app = local::app(&self.data_dir, &slug, &|id| self.shared.catalog.is_known(id))?;
                self.forget_dropped(&app)?;
                self.registry.save(app)?;
                self.apps_changed();
                let mark = local::applied_mark(&self.data_dir, &slug);
                fs::create_dir_all(mark.parent().unwrap_or(&self.data_dir)).map_err(|e| e.to_string())?;
                fs::write(&mark, format!("{:?}", std::time::SystemTime::now())).map_err(|e| e.to_string())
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
        if let Some(launchers) = self.launchers.clone() {
            let (registry, proxy) = (self.registry.clone(), self.proxy.clone());
            thread::spawn(move || {
                if let Err(e) = launchers.open(&app.id, &registry.list()) {
                    post(&proxy, move || dialogs::error("Could not open", &e));
                }
            });
            return Ok(());
        }
        if self.own.as_ref().is_some_and(|own| *own != app.id) {
            thread::spawn(move || launchers::open_other(&app.id).map_err(|e| eprintln!("open: {e}")));
            return Ok(());
        }
        if let Some(open) = self.open.get(&app.id) {
            open.show();
            return Ok(());
        }
        self.ask_at_open(&app);
        // macOS answers for each Mac app, so it asks here and not in the service, which installed the app.
        let granted: Vec<String> = self
            .available(&app)
            .into_iter()
            .map(|c| c.id)
            .filter(|id| self.shared.store.grant(&app.id, id) == Some(Grant::Granted))
            .collect();
        // Waits for the user's answers, so not on this thread.
        thread::spawn(move || modules::ask_system(&granted));
        let window = WindowBuilder::new()
            .with_title(&app.name)
            .with_inner_size(LogicalSize::new(1000.0, 720.0))
            .build(target)
            .map_err(|e| e.to_string())?;
        let session = Session::new(app.clone(), self.shared.clone(), self.reply_to(&app.id));
        let (webview, delegates) = match web::build(&window, &app, &self.data_dir, session.clone(), self.proxy.clone()) {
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
        if let Some(slug) = local::slug_of(&app.origin) {
            self.watch(slug, &app.id, &session);
        }
        if let Some(menu) = &self.app_menu {
            menu.set_app(&app.name);
        }
        target.set_activation_policy_at_runtime(ActivationPolicy::Regular);
        window.set_focus();
        self.taps.windows.lock().unwrap().insert(web::window_number(&webview), app.id.clone());
        self.windows.insert(window.id(), app.id.clone());
        self.open.insert(app.id.clone(), Open { app, session, webview, _delegates: delegates, window, kept: None, small: None });
        Ok(())
    }

    /// While `session` is open: tells the loop when the Agent changed the app. The Agent and the service are other
    /// processes, so this looks at a file they write.
    fn watch(&self, slug: &str, id: &str, session: &Arc<Session>) {
        let mark = local::applied_mark(&self.data_dir, slug);
        let (id, proxy, session) = (id.to_string(), self.proxy.clone(), Arc::downgrade(session));
        thread::spawn(move || {
            let mut last = fs::read(&mark).ok();
            while session.strong_count() > 0 {
                thread::sleep(Duration::from_millis(500));
                let now = fs::read(&mark).ok();
                if now != last {
                    last = now;
                    let _ = proxy.send_event(UserEvent::Changed(id.clone()));
                }
            }
        });
    }

    /// Closes one app's window and session. Returns whether it was open.
    fn close_app(&mut self, id: &str) -> bool {
        let Some(open) = self.open.remove(id) else { return false };
        self.windows.remove(&open.window.id());
        self.taps.windows.lock().unwrap().remove(&web::window_number(&open.webview));
        open.session.close();
        web::detach(&open.webview);
        true
    }

    /// The open app whose window has the keyboard.
    fn front(&self) -> Option<&App> {
        self.open.values().find(|open| open.window.is_focused()).map(|open| &open.app)
    }

    /// After a window closed: a web app's process ends with its window, and the service leaves the Dock.
    fn closed(&self, target: &EventLoopWindowTarget<UserEvent>, flow: &mut ControlFlow) {
        if self.own.is_some() && self.open.is_empty() {
            *flow = ControlFlow::Exit;
        } else {
            self.maybe_accessory(target);
        }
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

    /// A link out of an app: an install link opens the install sheet, an installed app's address opens that app, and
    /// anything else goes to the browser. Nothing installs without the sheet's own Install button. A page's script can
    /// follow links too, so there is a limit, and a lower one (enough for a sign-in's redirects) without a recent tap.
    fn link(&mut self, from: &str, url: String, clicked: bool, target: &EventLoopWindowTarget<UserEvent>) {
        static LINKS: Rate = Rate::new(30, Duration::from_secs(60));
        static UNTAPPED: Rate = Rate::new(5, Duration::from_secs(60));
        let tapped = self.taps.last.lock().unwrap().get(from).is_some_and(|at| at.elapsed() < Duration::from_secs(5));
        if !LINKS.take(from) || (!tapped && !UNTAPPED.take(from)) {
            return;
        }
        if clicked {
            match registry::install_link(&url) {
                Some(Ok(address)) if self.own.is_some() => {
                    thread::spawn(move || launchers::ask_install(&address).map_err(|e| eprintln!("install: {e}")));
                    return;
                }
                Some(Ok(address)) => return self.install(address),
                Some(Err(e)) => return dialogs::error("Could not install", &e),
                None => {}
            }
            let other = self.registry.list().into_iter().find(|app| app.id != from && url.starts_with(&app.scope));
            if let Some(app) = other {
                if let Err(e) = self.open_app(app, target) {
                    dialogs::error("Could not open", &e);
                }
                return;
            }
        }
        web::open_in_browser(&url);
    }

    /// A capability the new version `app` no longer has must not come back allowed.
    fn forget_dropped(&self, app: &App) -> Result<(), String> {
        for old in self.registry.get(&app.id).map(|old| old.capabilities).unwrap_or_default() {
            if app.capabilities.iter().all(|c| c.id != old.id) {
                self.shared.store.clear_grant(&app.id, &old.id)?;
            }
        }
        Ok(())
    }

    fn save_and_open(&mut self, app: App, target: &EventLoopWindowTarget<UserEvent>) {
        if let Err(e) = self.forget_dropped(&app).and_then(|()| self.registry.save(app.clone())) {
            return dialogs::error("Could not install", &e);
        }
        // The install sheet listed these, so Install is the answer.
        self.allow(&app, &self.available(&app));
        self.apps_changed();
        if let Err(e) = self.open_app(app, target) {
            dialogs::error("Could not open", &e);
        }
    }

    /// What the app declares and this platform has. The rest stays undecided: it must not switch itself on in a later
    /// version.
    fn available(&self, app: &App) -> Vec<Declared> {
        let here = self.shared.catalog.capabilities();
        app.capabilities.iter().filter(|c| here.contains(&c.id)).cloned().collect()
    }

    fn allow(&self, app: &App, capabilities: &[Declared]) {
        for declared in capabilities {
            if let Err(e) = self.shared.store.set_grant(&app.id, &declared.id, Grant::Granted) {
                return dialogs::error("Could not save the permission", &e);
            }
        }
    }

    /// Everything still undecided in one question when the app opens, not one at a time as it is used. After "Not Now"
    /// each one asks at its first use. For files in one folder the question is the folder picker.
    fn ask_at_open(&self, app: &App) {
        let open: Vec<Declared> = self
            .available(app)
            .into_iter()
            .filter(|c| !bridge::is_folder_only(&c.id) && self.shared.store.grant(&app.id, &c.id).is_none())
            .collect();
        if !open.is_empty() && dialogs::allow_all(app, &open) {
            self.allow(app, &open);
        }
    }

    fn uninstall(&mut self, id: &str, target: &EventLoopWindowTarget<UserEvent>) {
        self.close_app(id);
        if let Some(launchers) = &self.launchers {
            launchers.quit(id);
        }
        if let Some(app) = self.registry.get(id) {
            modules::keystore::forget(&app);
            // The user's own work, so it goes to the Trash.
            if let Some(slug) = local::slug_of(&app.origin) {
                let _ = modules::files::trash_path(&local::folder(&self.data_dir, slug));
            }
        }
        if let Err(e) = self.registry.remove(id) {
            dialogs::error("Could not uninstall", &e);
        }
        if let Err(e) = self.shared.store.forget(id) {
            dialogs::error("Could not uninstall", &e);
        }
        self.apps_changed();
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
            // The Store is a website like any other, so the first time it goes through the install sheet.
            TrayAction::Store => match self.registry.list().into_iter().find(|app| app.start_url == STORE) {
                Some(app) => {
                    if let Err(e) = self.open_app(app, target) {
                        dialogs::error("Could not open", &e);
                    }
                }
                None => self.install(STORE.into()),
            },
            TrayAction::Install => {
                if let Some(address) = dialogs::address() {
                    self.install(address);
                }
            }
            TrayAction::QuitApp => {
                if let Some(id) = self.front().map(|app| app.id.clone()) {
                    self.close_app(&id);
                }
                self.closed(target, flow);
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

    fn apps_changed(&self) {
        self.refresh_tray();
        self.update_launchers();
    }

    fn update_launchers(&self) {
        if let Some(launchers) = &self.launchers {
            let registry = self.registry.clone();
            launchers.update(move || registry.list());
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
