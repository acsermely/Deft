//! The Linux side of a web app's window: WebKitGTK in the window's box. WebKitGTK does not say which frame posted a
//! message, and its message handler is visible in every frame, so every bridge post carries a token that only the
//! main frame's script knows (see [`init_script`]). The navigation policy, new windows, permissions and crashes are
//! decided here, where the Mac side decides them in its delegates.
use super::{decide, decide_frame, init_script, url_origin, Nav, HANDLER};
use crate::{
    bridge::{Sender, Session},
    local,
    types::App,
    ui::{dialogs, TrayAction},
};
use crate::host::UserEvent;
use gtk::{gdk, glib, glib::object::{Cast, ObjectExt, ObjectType}, prelude::WidgetExt};
use javascriptcore::ValueExt;
use std::{
    cell::RefCell,
    collections::HashMap,
    path::Path,
    process::Stdio,
    rc::Rc,
    sync::Arc,
    thread,
    time::{Duration, Instant},
};
use tao::{event_loop::{EventLoopProxy, EventLoopWindowTarget}, platform::unix::WindowExtUnix, window::Window};
use webkit2gtk::*;
use wry::{
    http::{Response, StatusCode},
    NewWindowFeatures, NewWindowResponse, WebContext, WebView, WebViewBuilder, WebViewBuilderExtUnix, WebViewExtUnix,
};
use std::borrow::Cow;

/// Nothing to keep: the taps watcher lives in [`TAPS`] and the windows connect to it in [`build`].
pub type TapWatch = ();

/// Whether a window-less app keeps going. WebKitGTK has no switch that keeps a hidden page at full speed, so this only
/// records the request.
#[derive(Default)]
pub struct Keep(bool);

impl Keep {
    pub fn on(&self) -> bool {
        self.0
    }
}

/// Reports one window number, see [`watch_taps`].
type TapSink = Rc<dyn Fn(isize)>;

thread_local! {
    /// The tap sink from [`watch_taps`], read by the windows [`build`] makes after it. GTK runs on this thread only.
    static TAPS: RefCell<Option<TapSink>> = RefCell::new(None);
}

/// Linux has no Dock to hide: the service only shows its window and tray.
pub fn set_accessory(_target: &EventLoopWindowTarget<UserEvent>) {}

pub fn set_regular(_target: &EventLoopWindowTarget<UserEvent>) {}

pub fn reload(webview: &WebView) {
    let _ = webview.reload();
}

pub fn keep_running(keep: &mut Keep, _webview: &WebView, on: bool) {
    keep.0 = on;
}

/// Hands a link to the default browser. The argument goes straight to `xdg-open`, never through a shell.
pub fn open_in_browser(url: &str) {
    let spawned = std::process::Command::new("xdg-open")
        .arg(url)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn();
    match spawned {
        // Waited for on a thread of its own, so the browser does not stay a zombie of this process.
        Ok(mut child) => {
            thread::spawn(move || {
                let _ = child.wait();
            });
        }
        Err(e) => eprintln!("barebone: could not open {url}: {e}"),
    }
}

/// The call that hands one reply to the page.
pub fn run_script(webview: &WebView, script: &str) {
    let _ = webview.evaluate_script(script);
}

/// Records where the taps go. Each window [`build`] makes reports its clicks and key presses to `on_tap`.
pub fn watch_taps(on_tap: impl Fn(isize) + 'static) -> TapWatch {
    TAPS.with(|sink| *sink.borrow_mut() = Some(Rc::new(on_tap)));
}

/// The number of the window that shows `webview`, as [`watch_taps`] reports clicks. The address of the WebKit view is
/// unique while it lives, which is all the tap table needs.
pub fn window_number(webview: &WebView) -> isize {
    webview.webview().as_ptr() as isize
}

/// Removes the message handler, so a closed app's session is not kept alive by WebKit.
pub fn detach(webview: &WebView) {
    if let Some(manager) = webview.webview().user_content_manager() {
        manager.unregister_script_message_handler(HANDLER);
    }
}

/// Keeps the browsing context (and so the page's data folder) alive as long as the webview.
pub struct Delegates {
    _context: WebContext,
}

/// 128 random bits as hex: the secret that marks the bridge's posts.
fn token() -> Result<String, String> {
    let mut bytes = [0u8; 16];
    getrandom::fill(&mut bytes).map_err(|e| format!("random token: {e}"))?;
    Ok(bytes.iter().map(|b| format!("{b:02x}")).collect())
}

/// What a permission request asks for, in the words the user reads. None = one we do not give (WebKit refuses it).
enum Wanted {
    /// Pointer lock: a game or a viewer takes the mouse. It asks for nothing the user can see, so it is allowed.
    PointerLock,
    Words(&'static str),
}

fn wanted(request: &PermissionRequest) -> Option<Wanted> {
    if request.is::<PointerLockPermissionRequest>() {
        return Some(Wanted::PointerLock);
    }
    if let Some(media) = request.dynamic_cast_ref::<UserMediaPermissionRequest>() {
        return match (media.is_for_video_device(), media.is_for_audio_device()) {
            (true, true) => Some(Wanted::Words("use your camera and microphone")),
            (true, false) => Some(Wanted::Words("use your camera")),
            (false, true) => Some(Wanted::Words("use your microphone")),
            (false, false) => None,
        };
    }
    if request.is::<GeolocationPermissionRequest>() {
        return Some(Wanted::Words("use your location"));
    }
    if request.is::<NotificationPermissionRequest>() {
        return Some(Wanted::Words("show notifications"));
    }
    None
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
    let vbox = window.default_vbox().ok_or("the window has no box for its webview")?;
    let token = token()?;
    // Each app keeps its own page data, like its own Mac app does.
    let mut context = WebContext::new(Some(data_dir.join("web").join(&app.id)));

    let mut builder = WebViewBuilder::new_with_web_context(&mut context)
        .with_devtools(true)
        .with_initialization_script_for_main_only(init_script(&app.origin, Some(&token)), true);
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
    let (win_scope, win_origin, win_id) = (app.scope.clone(), app.origin.clone(), app.id.clone());
    let new_window_proxy = proxy.clone();
    let builder = builder.with_new_window_req_handler(move |url: String, _features: NewWindowFeatures| {
        match decide(&url, &win_scope, &win_origin) {
            Nav::Allow => {
                let _ = new_window_proxy.send_event(UserEvent::Navigate { app: win_id.clone(), url });
            }
            // A pop-up only opens from a click (see the policy below), so this one follows a user's click.
            Nav::Browser => {
                let _ = new_window_proxy.send_event(UserEvent::Link { app: win_id.clone(), url, clicked: true });
            }
            Nav::Block => {}
        }
        NewWindowResponse::Deny
    });
    let webview = builder.build_gtk(vbox).map_err(|e| e.to_string())?;
    let page = webview.webview();
    if let Some(settings) = WebViewExt::settings(&page) {
        // Scripts may not open windows by themselves; a click still may (see the policy below).
        settings.set_javascript_can_open_windows_automatically(false);
    }

    // Our own handler, not wry's `ipc`. It trusts a post only with the token, and takes the origin from the page
    // itself, not from the frame that posted.
    let manager = page.user_content_manager().ok_or("the webview has no message handlers")?;
    if !manager.register_script_message_handler(HANDLER) {
        return Err("the bridge's message handler could not be registered".into());
    }
    let (weak, bridge_session, bridge_token) = (page.downgrade(), session.clone(), token.clone());
    manager.connect_script_message_received(Some(HANDLER), move |_, message| {
        let Some(posted) = message.js_value().filter(|v| v.is_string()).map(|v| v.to_str().to_string()) else { return };
        let Some(body) = posted.strip_prefix(bridge_token.as_str()) else { return };
        let Some(page) = weak.upgrade() else { return };
        let Some(origin) = url_origin(&page.uri().map(|u| u.to_string()).unwrap_or_default()) else { return };
        bridge_session.on_message(body, &Sender { origin, main_frame: true });
    });

    navigation(&page, app, proxy.clone());
    permissions(&page, app);
    crashes(&page, session.clone());
    taps_and_keys(&page, window_number(&webview), proxy);

    Ok((webview, Delegates { _context: context }))
}

/// The navigation policy. WebKitGTK does not say whether a page or a frame navigates, so the first decision lets
/// http(s) through and the response decides: a main-frame response that leaves the app is ignored and handed to the
/// browser, a sub-frame response is checked on its own. A clicked link that leaves the app goes to the browser at once,
/// even from a frame: loading it here first would use up a link that works only once.
fn navigation(page: &webkit2gtk::WebView, app: &App, proxy: EventLoopProxy<UserEvent>) {
    let (scope, origin, id) = (app.scope.clone(), app.origin.clone(), app.id.clone());
    page.connect_decide_policy(move |_page, decision, kind| {
        match kind {
            PolicyDecisionType::NavigationAction | PolicyDecisionType::NewWindowAction => {
                let new_window = kind == PolicyDecisionType::NewWindowAction;
                navigation_action(decision, new_window, &scope, &origin, &id, &proxy)
            }
            PolicyDecisionType::Response => response(decision, &scope, &origin, &id, &proxy),
            _ => false,
        }
    });
}

fn navigation_action(
    decision: &PolicyDecision,
    new_window: bool,
    scope: &str,
    origin: &str,
    id: &str,
    proxy: &EventLoopProxy<UserEvent>,
) -> bool {
    let Some(nav) = decision.dynamic_cast_ref::<NavigationPolicyDecision>() else { return false };
    let Some(action) = nav.navigation_action() else { return false };
    let gesture = action.is_user_gesture();
    if new_window {
        // A pop-up needs a click. The new-window handler then decides where it goes.
        if gesture { decision.use_() } else { decision.ignore() }
        return true;
    }
    let url = action.request().and_then(|r| r.uri()).map(|u| u.to_string()).unwrap_or_default();
    let clicked = action.navigation_type() == NavigationType::LinkClicked && gesture;
    if clicked && decide(&url, scope, origin) == Nav::Browser {
        let _ = proxy.send_event(UserEvent::Link { app: id.to_string(), url, clicked });
        decision.ignore();
        return true;
    }
    let web = url.starts_with("http://") || url.starts_with("https://");
    if web || decide_frame(&url, scope, origin) == Nav::Allow {
        decision.use_();
    } else {
        if gesture && (url.starts_with("mailto:") || url.starts_with("tel:")) {
            let _ = proxy.send_event(UserEvent::Link { app: id.to_string(), url, clicked: true });
        }
        decision.ignore();
    }
    true
}

fn response(
    decision: &PolicyDecision,
    scope: &str,
    origin: &str,
    id: &str,
    proxy: &EventLoopProxy<UserEvent>,
) -> bool {
    let Some(response) = decision.dynamic_cast_ref::<ResponsePolicyDecision>() else { return false };
    let url = response.request().and_then(|r| r.uri()).map(|u| u.to_string()).unwrap_or_default();
    if response.is_main_frame_main_resource() {
        let nav = decide(&url, scope, origin);
        if nav == Nav::Allow {
            return false;
        }
        if nav == Nav::Browser {
            let _ = proxy.send_event(UserEvent::Link { app: id.to_string(), url, clicked: false });
        }
        decision.ignore();
        return true;
    }
    if decide_frame(&url, scope, origin) == Nav::Allow {
        return false;
    }
    decision.ignore();
    true
}

/// How many requests of one kind may wait for the same answer; more are refused.
const MAX_WAITING: usize = 32;

/// Camera, microphone, location and notifications: asked once per window, with a dialog that names the app. WebKitGTK
/// refuses all of them by default, so anything not answered here stays refused.
fn permissions(page: &webkit2gtk::WebView, app: &App) {
    // Answers given in this window; the answer lasts as long as the window.
    let answers: Rc<RefCell<HashMap<&'static str, bool>>> = Rc::default();
    // Requests that wait for an answer. One question is shown for all of the same kind, however often the page asks.
    let waiting: Rc<RefCell<HashMap<&'static str, Vec<webkit2gtk::PermissionRequest>>>> = Rc::default();
    let (origin, app) = (app.origin.clone(), app.clone());
    page.connect_permission_request(move |page, request| {
        let words = match wanted(request) {
            None => return false,
            Some(Wanted::PointerLock) => {
                request.allow();
                return true;
            }
            Some(Wanted::Words(words)) => words,
        };
        // Only the app's own pages may ask: a page that moved to another site is refused.
        if url_origin(&page.uri().map(|u| u.to_string()).unwrap_or_default()).as_deref() != Some(origin.as_str()) {
            request.deny();
            return true;
        }
        let known = answers.borrow().get(words).copied();
        if let Some(allowed) = known {
            if allowed { request.allow() } else { request.deny() }
            return true;
        }
        if let Some(others) = waiting.borrow_mut().get_mut(words) {
            if others.len() < MAX_WAITING { others.push(request.clone()) } else { request.deny() }
            return true;
        }
        waiting.borrow_mut().insert(words, vec![request.clone()]);
        // The dialog runs later, not inside this signal: the requests are answered when the user has chosen.
        let (app, answers, waiting) = (app.clone(), answers.clone(), waiting.clone());
        glib::idle_add_local_once(move || {
            let allowed = dialogs::permission(&app, words);
            answers.borrow_mut().insert(words, allowed);
            let asked = waiting.borrow_mut().remove(words).unwrap_or_default();
            for request in asked {
                if allowed { request.allow() } else { request.deny() }
            }
        });
        true
    });
}

/// Reloads a page whose process crashed, at most three times a minute: a page that crashes at once would loop. A crash
/// (or a page over its memory limit) is an error in the app's log; the other reasons are the system taking the page away.
fn crashes(page: &webkit2gtk::WebView, session: Arc<Session>) {
    let recent: RefCell<Vec<Instant>> = RefCell::new(Vec::new());
    page.connect_web_process_terminated(move |page, reason| {
        if matches!(reason, WebProcessTerminationReason::Crashed | WebProcessTerminationReason::ExceededMemoryLimit) {
            session.crashed();
        }
        let now = Instant::now();
        let mut recent = recent.borrow_mut();
        recent.retain(|at| now.duration_since(*at) < Duration::from_secs(60));
        if recent.len() < 3 {
            recent.push(now);
            WebViewExt::reload(page);
        }
    });
}

/// Clicks and key presses of this window count as the user's, as on Mac. The page still gets them. Ctrl+Q and Ctrl+W
/// close the app's window (there is no menu bar here), Ctrl+R and F5 reload.
fn taps_and_keys(page: &webkit2gtk::WebView, number: isize, proxy: EventLoopProxy<UserEvent>) {
    let Some(tap) = TAPS.with(|sink| sink.borrow().clone()) else { return };
    let tap_press = tap.clone();
    page.connect_button_press_event(move |_, event| {
        // Events sent by another program (xdotool, a screen reader) are not the user.
        if !event.is_send_event() {
            tap_press(number);
        }
        glib::Propagation::Proceed
    });
    let tap_release = tap.clone();
    page.connect_button_release_event(move |_, event| {
        if !event.is_send_event() {
            tap_release(number);
        }
        glib::Propagation::Proceed
    });
    page.connect_key_press_event(move |page, event| {
        if !event.is_send_event() {
            tap(number);
        }
        let ctrl = event.state().contains(gdk::ModifierType::CONTROL_MASK);
        let key = event.keyval().to_lower();
        let close = ctrl && (key == gdk::keys::constants::q || key == gdk::keys::constants::w);
        let reload = (ctrl && key == gdk::keys::constants::r) || key == gdk::keys::constants::F5;
        if close {
            let _ = proxy.send_event(UserEvent::Tray(TrayAction::QuitApp));
            return glib::Propagation::Stop;
        }
        if reload {
            WebViewExt::reload(page);
            return glib::Propagation::Stop;
        }
        glib::Propagation::Proceed
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tokens_are_128_bits_of_hex() {
        let (a, b) = (token().unwrap(), token().unwrap());
        assert_eq!(a.len(), 32);
        assert!(a.bytes().all(|c| c.is_ascii_hexdigit()));
        assert_ne!(a, b);
    }
}
