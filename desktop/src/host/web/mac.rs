//! The macOS side of a web app's window: WebKit through objc2, the Mac-only message handler and navigation delegate, and
//! the activity token that keeps a window-less app running. The rules shared with Linux (what may load, what the
//! bridge script says) are in [`super`].
use super::{decide, decide_frame, id_bytes, init_script, origin_string, Nav};
use crate::{
    bridge::{Sender, Session},
    host::UserEvent,
    local,
    types::App,
};
use objc2::{define_class, msg_send, rc::Retained, runtime::{AnyObject, NSObject, ProtocolObject}, DeclaredClass, MainThreadOnly};
use objc2_app_kit::{NSEvent, NSEventMask};
use objc2_foundation::{ns_string, MainThreadMarker, NSObjectProtocol, NSString};
use objc2_web_kit::{
    WKInactiveSchedulingPolicy, WKNavigationAction, WKNavigationActionPolicy, WKNavigationDelegate, WKNavigationType, WKScriptMessage, WKScriptMessageHandler,
    WKUserContentController, WKWebView,
};
use std::{borrow::Cow, path::Path, sync::Arc};
use tao::{
    event_loop::{EventLoopProxy, EventLoopWindowTarget},
    platform::macos::{ActivationPolicy, EventLoopWindowTargetExtMacOS},
    window::Window,
};
use wry::{http::{Response, StatusCode}, NewWindowFeatures, NewWindowResponse, WebView, WebViewBuilder, WebViewBuilderExtDarwin, WebViewExtMacOS};

/// The service leaves the Dock: its menu bar item is all there is.
pub fn set_accessory(target: &EventLoopWindowTarget<UserEvent>) {
    target.set_activation_policy_at_runtime(ActivationPolicy::Accessory);
}

/// A window is open, so the app has a Dock icon and menus.
pub fn set_regular(target: &EventLoopWindowTarget<UserEvent>) {
    target.set_activation_policy_at_runtime(ActivationPolicy::Regular);
}

/// The activity token a window-less app holds (see [`keep_running`]).
#[derive(Default)]
pub struct Keep(Option<Retained<ProtocolObject<dyn NSObjectProtocol>>>);

impl Keep {
    pub fn on(&self) -> bool {
        self.0.is_some()
    }
}

/// Reloads the page.
pub fn reload(webview: &WebView) {
    unsafe { webview.webview().reload() };
}

/// WebKit pauses a page nobody sees; `on` lets this one go on.
pub fn keep_running(keep: &mut Keep, webview: &WebView, on: bool) {
    let info = objc2_foundation::NSProcessInfo::processInfo();
    if let Some(token) = keep.0.take() {
        unsafe { info.endActivity(&token) };
    }
    if on {
        let options = objc2_foundation::NSActivityOptions::UserInitiatedAllowingIdleSystemSleep;
        let why = objc2_foundation::ns_string!("The app keeps running with its window closed");
        keep.0 = Some(info.beginActivityWithOptions_reason(options, why));
    }
    let policy = if on { WKInactiveSchedulingPolicy::None } else { WKInactiveSchedulingPolicy::Suspend };
    unsafe { webview.webview().configuration().preferences().setInactiveSchedulingPolicy(policy) };
}

/// Hands a link to the default browser. The argument goes straight to `open`, never through a shell.
pub fn open_in_browser(url: &str) {
    if let Err(e) = std::process::Command::new("open").arg(url).spawn() {
        eprintln!("barebone: could not open {url}: {e}");
    }
}

/// The call that hands one reply to the page.
pub fn run_script(webview: &WebView, script: &str) {
    unsafe { webview.webview().evaluateJavaScript_completionHandler(&NSString::from_str(script), None) };
}

/// Keeps the click watcher alive.
pub type TapWatch = Option<Retained<AnyObject>>;

/// Tells `on_tap` the number of each window of ours the user clicks or types in. WebKit handles the event as usual.
pub fn watch_taps(on_tap: impl Fn(isize) + 'static) -> TapWatch {
    let block = block2::RcBlock::new(move |event: std::ptr::NonNull<NSEvent>| -> *mut NSEvent {
        on_tap(unsafe { event.as_ref() }.windowNumber());
        event.as_ptr()
    });
    let mask = NSEventMask::LeftMouseDown | NSEventMask::LeftMouseUp | NSEventMask::KeyDown;
    unsafe { NSEvent::addLocalMonitorForEventsMatchingMask_handler(mask, &block) }
}

/// The number of the window that shows `webview`, as [`watch_taps`] reports clicks.
pub fn window_number(webview: &WebView) -> isize {
    webview.ns_window().windowNumber()
}

/// Removes the message handler, so a closed app's session is not kept alive by WebKit.
pub fn detach(webview: &WebView) {
    let manager = webview.manager();
    unsafe { manager.removeScriptMessageHandlerForName(ns_string!("barebone")) };
}

/// WebKit keeps page data per Mac app. Until 23 December 2026 all web apps ran inside Barebone.app, so a web app's first
/// start as its own Mac app copies what it had there. The old data stays.
fn bring_data(id: &str) {
    let Some(home) = std::env::var_os("HOME").filter(|_| crate::launchers::own_app().is_some()) else { return };
    let webkit = std::path::PathBuf::from(home).join("Library/WebKit");
    let store = format!("WebsiteDataStore/{}-{}-{}-{}-{}", &id[..8], &id[8..12], &id[12..16], &id[16..20], &id[20..]);
    let old = webkit.join("app.barebone.desktop").join(&store);
    let new = webkit.join(format!("app.barebone.web.{id}")).join(&store);
    if new.exists() || !old.exists() {
        return;
    }
    let part = new.with_extension("part");
    let _ = std::fs::remove_dir_all(&part);
    let copied = std::fs::create_dir_all(new.parent().unwrap_or(&new)).is_ok()
        && std::process::Command::new("/bin/cp").arg("-Rc").args([&old, &part]).status().is_ok_and(|s| s.success())
        && std::fs::rename(&part, &new).is_ok();
    if !copied {
        eprintln!("The page data of {id} was not copied from {}", old.display());
    }
}

pub struct MessageIvars {
    on_message: Box<dyn Fn(String, Sender)>,
}

define_class!(
    #[unsafe(super(NSObject))]
    #[thread_kind = MainThreadOnly]
    #[ivars = MessageIvars]
    pub struct MessageHandler;

    unsafe impl NSObjectProtocol for MessageHandler {}

    unsafe impl WKScriptMessageHandler for MessageHandler {
        #[unsafe(method(userContentController:didReceiveScriptMessage:))]
        fn did_receive(&self, _controller: &WKUserContentController, message: &WKScriptMessage) {
            unsafe {
                let body = message.body();
                let Ok(body) = body.downcast::<NSString>() else { return };
                let frame = message.frameInfo();
                let security = frame.securityOrigin();
                let origin = origin_string(
                    &security.protocol().to_string(),
                    &security.host().to_string(),
                    security.port() as i64,
                );
                let from = Sender { origin, main_frame: frame.isMainFrame() };
                (self.ivars().on_message)(body.to_string(), from);
            }
        }
    }
);

impl MessageHandler {
    fn new(on_message: Box<dyn Fn(String, Sender)>, mtm: MainThreadMarker) -> Retained<Self> {
        let this = mtm.alloc::<Self>().set_ivars(MessageIvars { on_message });
        unsafe { msg_send![super(this), init] }
    }
}

pub struct NavigationIvars {
    app: String,
    scope: String,
    origin: String,
    proxy: EventLoopProxy<UserEvent>,
    /// Told when the page's process crashes, for the app's log.
    session: Arc<Session>,
}

// Ours instead of wry's navigation handler, which is not told whether a page or a frame inside it navigates.
define_class!(
    #[unsafe(super(NSObject))]
    #[thread_kind = MainThreadOnly]
    #[ivars = NavigationIvars]
    pub struct NavigationDelegate;

    unsafe impl NSObjectProtocol for NavigationDelegate {}

    unsafe impl WKNavigationDelegate for NavigationDelegate {
        #[unsafe(method(webView:decidePolicyForNavigationAction:decisionHandler:))]
        fn decide_policy(
            &self,
            _webview: &WKWebView,
            action: &WKNavigationAction,
            handler: &block2::DynBlock<dyn Fn(WKNavigationActionPolicy)>,
        ) {
            let url = unsafe { action.request() }.URL().and_then(|u| u.absoluteString());
            let url = url.map(|u| u.to_string()).unwrap_or_default();
            let NavigationIvars { app, scope, origin, proxy, .. } = self.ivars();
            // No target frame means a new window; the new-window handler decides that one.
            let nav = match unsafe { action.targetFrame() } {
                None => Nav::Allow,
                Some(frame) if unsafe { frame.isMainFrame() } => decide(&url, scope, origin),
                Some(_) => decide_frame(&url, scope, origin),
            };
            if nav == Nav::Browser {
                let clicked = unsafe { action.navigationType() } == WKNavigationType::LinkActivated;
                let _ = proxy.send_event(UserEvent::Link { app: app.clone(), url, clicked });
            }
            let policy = if nav == Nav::Allow { WKNavigationActionPolicy::Allow } else { WKNavigationActionPolicy::Cancel };
            handler.call((policy,));
        }

        /// The page's process crashed: load the page again rather than leave a blank window.
        #[unsafe(method(webViewWebContentProcessDidTerminate:))]
        fn terminated(&self, webview: &WKWebView) {
            self.ivars().session.crashed();
            unsafe { webview.reload() };
        }
    }
);

/// The Objective-C objects WebKit points to but does not keep alive.
pub struct Delegates {
    _messages: Retained<MessageHandler>,
    _navigation: Retained<NavigationDelegate>,
}

/// The webview for `app`, with no page yet. The bridge script and the message handler are in place before the caller
/// loads `app.start_url`. Links that leave the app go to the browser, and a new window for the same app loads here.
pub fn build(
    window: &Window,
    app: &App,
    data_dir: &Path,
    session: Arc<Session>,
    proxy: EventLoopProxy<UserEvent>,
) -> Result<(WebView, Delegates), String> {
    let nav_proxy = proxy.clone();
    let mtm = MainThreadMarker::new().ok_or("the webview must be built on the main thread")?;
    let data_store = id_bytes(&app.id).ok_or("the app id is not 32 hex digits")?;
    bring_data(&app.id);
    let (win_scope, win_origin, win_id) = (app.scope.clone(), app.origin.clone(), app.id.clone());

    let mut builder = WebViewBuilder::new();
    if let Some(slug) = local::slug_of(&app.origin) {
        let (slug, folder, csp) = (slug.to_string(), local::folder(data_dir, slug), local::csp(app));
        builder = builder.with_custom_protocol(local::SCHEME.into(), move |_, request| {
            let uri = request.uri();
            let page = if uri.host() == Some(&slug) { local::serve(&folder, uri.path()) } else { None };
            let (status, mime, body) = page.map_or((404, "text/plain", vec![]), |p| (200, p.mime, p.body));
            let mut answer = Response::new(Cow::Owned(body));
            *answer.status_mut() = StatusCode::from_u16(status).unwrap_or_default();
            for (name, value) in [
                ("Content-Type", mime), ("Content-Security-Policy", &csp), ("Cache-Control", "no-store"),
                ("X-Content-Type-Options", "nosniff"),
            ] {
                if let Ok(value) = value.parse() {
                    answer.headers_mut().insert(name, value);
                }
            }
            answer
        });
    }
    let webview = builder
        .with_devtools(true)
        .with_data_store_identifier(data_store)
        .with_initialization_script_for_main_only(init_script(&app.origin, None), true)
        .with_new_window_req_handler(move |url: String, _features: NewWindowFeatures| {
            match decide(&url, &win_scope, &win_origin) {
                Nav::Allow => {
                    let _ = proxy.send_event(UserEvent::Navigate { app: win_id.clone(), url });
                }
                // Pop-ups from scripts are turned off below, so this one follows a user's click.
                Nav::Browser => {
                    let _ = proxy.send_event(UserEvent::Link { app: win_id.clone(), url, clicked: true });
                }
                Nav::Block => {}
            }
            NewWindowResponse::Deny
        })
        .build(window)
        .map_err(|e| e.to_string())?;

    unsafe { webview.webview().configuration().preferences().setJavaScriptCanOpenWindowsAutomatically(false) };

    // Our own handler, not wry's `ipc`: it tells the main frame from sub-frames and gives the real origin.
    let crash_session = Arc::clone(&session);
    let handler = MessageHandler::new(
        Box::new(move |raw: String, from: Sender| session.on_message(&raw, &from)),
        mtm,
    );
    let manager = webview.manager();
    unsafe { manager.addScriptMessageHandler_name(ProtocolObject::from_ref(&*handler), ns_string!("barebone")) };
    let navigation = mtm.alloc::<NavigationDelegate>()
        .set_ivars(NavigationIvars {
            app: app.id.clone(),
            scope: app.scope.clone(),
            origin: app.origin.clone(),
            proxy: nav_proxy,
            session: crash_session,
        });
    let navigation: Retained<NavigationDelegate> = unsafe { msg_send![super(navigation), init] };
    unsafe { webview.webview().setNavigationDelegate(Some(ProtocolObject::from_ref(&*navigation))) };
    Ok((webview, Delegates { _messages: handler, _navigation: navigation }))
}
