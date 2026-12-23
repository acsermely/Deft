//! One app's system webview: the bridge script, the navigation policy, and the one message handler it trusts.
use super::UserEvent;
use crate::{
    bridge::{Sender, Session},
    local,
    types::App,
};
use objc2::{define_class, msg_send, rc::Retained, runtime::{NSObject, ProtocolObject}, DeclaredClass, MainThreadOnly};
use objc2_app_kit::{NSEvent, NSEventMask};
use objc2_foundation::{ns_string, MainThreadMarker, NSObjectProtocol, NSString};
use objc2_web_kit::{
    WKInactiveSchedulingPolicy, WKNavigationAction, WKNavigationActionPolicy, WKNavigationDelegate, WKNavigationType, WKScriptMessage, WKScriptMessageHandler,
    WKUserContentController, WKWebView,
};
use serde_json::Value;
use std::{borrow::Cow, path::Path, sync::Arc};
use tao::{event_loop::EventLoopProxy, window::Window};
use wry::{http::{Response, StatusCode}, NewWindowFeatures, NewWindowResponse, WebView, WebViewBuilder, WebViewBuilderExtDarwin, WebViewExtMacOS};

/// The name the page's `window.jsBridge` listeners are called through; the host calls it with each reply.
const DELIVER: &str = "__bareboneDeliver";
/// The name of the one WebKit message handler the bridge posts to.
const HANDLER: &str = "barebone";
const BRIDGE: &str = include_str!("../../../samples/barebone-bridge.js");

/// Runs at document start, in the main frame, and only on the app's own origin.
pub fn init_script(origin: &str) -> String {
    format!(
        r#"(function () {{
  if (location.origin !== {origin}) return;
{policies}  var listeners = [];
  var port = {{
    postMessage: function (s) {{ window.webkit.messageHandlers.{HANDLER}.postMessage(s); }},
    addEventListener: function (type, fn) {{ if (type === 'message' && typeof fn === 'function') listeners.push(fn); }}
  }};
  Object.defineProperty(window, 'jsBridge', {{ value: port, writable: false, configurable: false, enumerable: true }});
  Object.defineProperty(window, '{DELIVER}', {{ enumerable: false, writable: false, configurable: false, value: function (s) {{
    listeners.slice().forEach(function (fn) {{ try {{ fn({{ data: s }}); }} catch (e) {{ console.error(e); }} }});
  }} }});
{BRIDGE}
}})();
"#,
        origin = js_string(origin),
        policies = if local::slug_of(origin).is_some() { local::POLICIES } else { "" },
    )
}

pub fn reload(webview: &WebView) {
    unsafe { webview.webview().reload() };
}

/// WebKit pauses a page nobody sees; `on` lets this one go on.
pub fn keep_running(webview: &WebView, on: bool) {
    let policy = if on { WKInactiveSchedulingPolicy::None } else { WKInactiveSchedulingPolicy::Suspend };
    unsafe { webview.webview().configuration().preferences().setInactiveSchedulingPolicy(policy) };
}

/// The call that hands one reply to the page.
pub fn deliver_script(value: &Value) -> String {
    format!("window.{DELIVER}({})", js_string(&serde_json::to_string(value).unwrap_or_default()))
}

/// A JavaScript string literal for `s`. JSON, except U+2028 and U+2029, which end a line in older engines.
pub fn js_string(s: &str) -> String {
    serde_json::to_string(s)
        .unwrap_or_default()
        .replace('\u{2028}', "\\u2028")
        .replace('\u{2029}', "\\u2029")
}

/// `scheme://host[:port]`, as `Url::origin().ascii_serialization()` writes it. Port 0 means the default port.
pub fn origin_string(scheme: &str, host: &str, port: i64) -> String {
    let default = matches!((scheme, port), ("https", 443) | ("http", 80));
    if port == 0 || default {
        format!("{scheme}://{host}")
    } else {
        format!("{scheme}://{host}:{port}")
    }
}

/// The origin of a URL, or None if it does not parse.
pub fn url_origin(url: &str) -> Option<String> {
    url::Url::parse(url).ok().map(|u| local::origin(&u))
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

/// The app id (hex of 16 bytes) as the data store identifier.
pub fn id_bytes(id: &str) -> Option<[u8; 16]> {
    if id.len() != 32 || !id.is_ascii() {
        return None;
    }
    let mut out = [0u8; 16];
    for (i, byte) in out.iter_mut().enumerate() {
        *byte = u8::from_str_radix(&id[2 * i..2 * i + 2], 16).ok()?;
    }
    Some(out)
}

#[derive(Debug, PartialEq)]
pub enum Nav {
    /// Stays in the app's window.
    Allow,
    /// Leaves the app: the default browser gets it, the webview does not.
    Browser,
    Block,
}

/// What to do with a navigation to `url` by an app with this scope and origin.
pub fn decide(url: &str, scope: &str, origin: &str) -> Nav {
    let Ok(parsed) = url::Url::parse(url) else { return Nav::Block };
    if url.starts_with(scope) || local::origin(&parsed) == origin {
        return Nav::Allow;
    }
    match parsed.scheme() {
        "about" if url == "about:blank" => Nav::Allow,
        "http" | "https" | "mailto" | "tel" => Nav::Browser,
        _ => Nav::Block,
    }
}

/// The same for a frame inside the page. Embedded https pages load in place; they never get the bridge, because the
/// message handler answers the main frame only.
pub fn decide_frame(url: &str, scope: &str, origin: &str) -> Nav {
    let embedded = ["https://", "about:", "blob:", "data:"].iter().any(|p| url.starts_with(p));
    if embedded || decide(url, scope, origin) == Nav::Allow {
        Nav::Allow
    } else {
        Nav::Block
    }
}

/// Hands a link to the default browser. The argument goes straight to `open`, never through a shell.
pub fn open_in_browser(url: &str) {
    if let Err(e) = std::process::Command::new("open").arg(url).spawn() {
        eprintln!("barebone: could not open {url}: {e}");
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
            let NavigationIvars { app, scope, origin, proxy } = self.ivars();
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
        .with_initialization_script_for_main_only(init_script(&app.origin), true)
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
        });
    let navigation: Retained<NavigationDelegate> = unsafe { msg_send![super(navigation), init] };
    unsafe { webview.webview().setNavigationDelegate(Some(ProtocolObject::from_ref(&*navigation))) };
    Ok((webview, Delegates { _messages: handler, _navigation: navigation }))
}

/// Runs `script` in the page. Not wry's `evaluate_script`: that waits for wry's own navigation delegate, replaced above.
pub fn run_script(webview: &WebView, script: &str) {
    unsafe { webview.webview().evaluateJavaScript_completionHandler(&NSString::from_str(script), None) };
}

/// Tells `on_tap` the number of each window of ours the user clicks or types in. WebKit handles the event as usual.
pub fn watch_taps(on_tap: impl Fn(isize) + 'static) -> Option<Retained<objc2::runtime::AnyObject>> {
    let block = block2::RcBlock::new(move |event: std::ptr::NonNull<NSEvent>| -> *mut NSEvent {
        on_tap(unsafe { event.as_ref() }.windowNumber());
        event.as_ptr()
    });
    let mask = NSEventMask::LeftMouseDown | NSEventMask::LeftMouseUp | NSEventMask::KeyDown;
    unsafe { NSEvent::addLocalMonitorForEventsMatchingMask_handler(mask, &block) }
}

pub fn window_number(webview: &WebView) -> isize {
    webview.ns_window().windowNumber()
}

/// Removes the message handler, so a closed app's session is not kept alive by WebKit.
pub fn detach(webview: &WebView) {
    let manager = webview.manager();
    unsafe { manager.removeScriptMessageHandlerForName(ns_string!("barebone")) };
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn origin_strings() {
        assert_eq!(origin_string("https", "a.com", 0), "https://a.com");
        assert_eq!(origin_string("https", "a.com", 443), "https://a.com");
        assert_eq!(origin_string("http", "a.com", 80), "http://a.com");
        assert_eq!(origin_string("http", "a.com", 8080), "http://a.com:8080");
        assert_eq!(origin_string("https", "a.com", 8443), "https://a.com:8443");
        assert_eq!(url_origin("https://a.com:443/x?y#z").as_deref(), Some("https://a.com"));
    }

    #[test]
    fn id_to_bytes() {
        let id = "000102030405060708090a0b0c0d0e0f";
        assert_eq!(id_bytes(id).unwrap()[15], 0x0f);
        assert_eq!(id_bytes(id).unwrap()[1], 0x01);
        assert!(id_bytes("short").is_none());
        assert!(id_bytes("zz0102030405060708090a0b0c0d0e0f").is_none());
    }

    #[test]
    fn navigation_decisions() {
        let (scope, origin) = ("https://app.example/", "https://app.example");
        assert_eq!(decide("https://app.example/inside", scope, origin), Nav::Allow);
        assert_eq!(decide("https://app.example/", "https://app.example/tool/", origin), Nav::Allow);
        assert_eq!(decide("about:blank", scope, origin), Nav::Allow);
        assert_eq!(decide("https://other.example/", scope, origin), Nav::Browser);
        assert_eq!(decide("http://other.example/", scope, origin), Nav::Browser);
        assert_eq!(decide("mailto:someone@example.com", scope, origin), Nav::Browser);
        assert_eq!(decide("tel:+3612345", scope, origin), Nav::Browser);
        assert_eq!(decide("file:///etc/passwd", scope, origin), Nav::Block);
        assert_eq!(decide("javascript:alert(1)", scope, origin), Nav::Block);
        assert_eq!(decide("data:text/html,hi", scope, origin), Nav::Block);
        assert_eq!(decide("not a url", scope, origin), Nav::Block);
    }

    #[test]
    fn script_escaping() {
        assert_eq!(js_string("a\"b\\"), "\"a\\\"b\\\\\"");
        assert_eq!(js_string("x\u{2028}y\u{2029}"), "\"x\\u2028y\\u2029\"");
        let call = deliver_script(&serde_json::json!({ "id": 1, "note": "</script>\u{2028}" }));
        assert!(call.starts_with(&format!("window.{DELIVER}(\"")));
        assert!(!call.contains('\u{2028}'));
    }

    #[test]
    fn init_script_is_guarded_by_origin() {
        let script = init_script("https://a.com");
        assert!(script.contains("if (location.origin !== \"https://a.com\") return;"));
        assert!(script.contains("window.webkit.messageHandlers.barebone.postMessage"));
        assert!(script.contains(DELIVER));
    }

    #[test]
    fn frames_load_https_in_place_and_never_reach_the_browser() {
        let (scope, origin) = ("https://a.example/", "https://a.example");
        assert_eq!(decide_frame("https://video.example/x", scope, origin), Nav::Allow);
        assert_eq!(decide_frame("http://video.example/x", scope, origin), Nav::Block);
        assert_eq!(decide_frame("mailto:x@a.example", scope, origin), Nav::Block);
        assert_eq!(decide_frame("file:///etc/passwd", scope, origin), Nav::Block);
    }
}
