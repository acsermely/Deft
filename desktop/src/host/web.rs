//! One app's system webview: the bridge script, the navigation policy, and the one message handler it trusts. What
//! differs per platform is the webview itself: [`mac`] (WebKit through objc2) and [`linux`] (WebKitGTK). Both export
//! the same functions, so the event loop in [`super`] does not know which one it has.
use crate::local;

#[cfg(target_os = "macos")]
mod mac;
#[cfg(target_os = "macos")]
pub use mac::*;

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
pub use linux::*;

/// The name the page's `window.jsBridge` listeners are called through; the host calls it with each reply.
const DELIVER: &str = "__bareboneDeliver";
/// The name of the one WebKit message handler the bridge posts to.
const HANDLER: &str = "barebone";
const BRIDGE: &str = include_str!("../../../samples/barebone-bridge.js");

/// Runs at document start, in the main frame, and only on the app's own origin. With a `token` (Linux), every post
/// starts with it: WebKitGTK does not say which frame posted, and its handler is visible in every frame, so the token
/// is what tells the bridge's posts from the rest. The token is a variable of this script, not text in a function, so
/// the page cannot read it from the functions' source. Without one (macOS) the script is the same as before.
pub fn init_script(origin: &str, token: Option<&str>) -> String {
    let (capture, post) = match token {
        None => (String::new(), format!("window.webkit.messageHandlers.{HANDLER}.postMessage(s);")),
        Some(token) => (
            format!(
                "  var token = {};\n\
                 // Captured now, before the page runs, so a later override cannot see the token.\n\
                 var send = window.webkit.messageHandlers.{HANDLER}.postMessage.bind(\
                     window.webkit.messageHandlers.{HANDLER});\n",
                js_string(token)
            ),
            "send(token + s);".to_string(),
        ),
    };
    // Only the agent-made apps record their errors (for develop.logs); a website's script stays as it was.
    let agent = local::slug_of(origin).is_some();
    let recorder = if agent { RECORDER.replace("__POST__", &post) } else { String::new() };
    format!(
        r#"(function () {{
  if (location.origin !== {origin}) return;
{policies}  var listeners = [];
{capture}  var port = {{
    postMessage: function (s) {{ {post} }},
    addEventListener: function (type, fn) {{ if (type === 'message' && typeof fn === 'function') listeners.push(fn); }}
  }};
  Object.defineProperty(window, 'jsBridge', {{ value: port, writable: false, configurable: false, enumerable: true }});
  Object.defineProperty(window, '{DELIVER}', {{ enumerable: false, writable: false, configurable: false, value: function (s) {{
    listeners.slice().forEach(function (fn) {{ try {{ fn({{ data: s }}); }} catch (e) {{ console.error(e); }} }});
  }} }});
{recorder}{BRIDGE}
}})();
"#,
        origin = js_string(origin),
        policies = if agent { local::POLICIES } else { "" },
    )
}

/// The page's errors for `develop.logs`, written into [`init_script`] of agent-made apps. It runs before the page, so
/// the functions it keeps are the browser's own, and it posts through the same `__POST__` as the bridge (with the token
/// on Linux). Its names are in a function of their own, apart from the bridge's. A report never throws into the page,
/// and a report started while another is being made (an argument's getter that logs, say) is dropped. Messages are cut
/// to 600 characters before they are posted.
const RECORDER: &str = r#"  (function () {
  var reflect = Reflect.apply;
  var stringify = JSON.stringify;
  var toText = String;
  var sliceText = String.prototype.slice;
  var ErrorType = Error;
  var busy = false;
  function guard(fn) {
    if (busy) return;
    busy = true;
    try { fn(); } catch (e) {} finally { busy = false; }
  }
  function clip(s) { return reflect(sliceText, s, [0, 600]); }
  function postLog(s) { __POST__ }
  // An Error reads as its name and message, an object as JSON (text when JSON cannot write it).
  function show(v) {
    try {
      if (typeof v === 'function') return '[function]';
      if (typeof v !== 'object' || v === null) return toText(v);
      if (v instanceof ErrorType) return toText(v.name) + ': ' + toText(v.message);
      var json = stringify(v);
      return typeof json === 'string' ? json : toText(v);
    } catch (e) {
      try { return toText(v); } catch (e2) { return '[unprintable]'; }
    }
  }
  function joinArgs(args) {
    var out = '';
    for (var i = 0; i < args.length && out.length < 600; i++) out += (i ? ' ' : '') + show(args[i]);
    return out;
  }
  function report(level, message, url, line) {
    var entry = { type: 'log', level: level, message: clip(toText(message)) };
    if (url) entry.url = clip(toText(url));
    if (line > 0) entry.line = line;
    postLog(stringify(entry));
  }
  function wrapConsole(level) {
    var original = console[level];
    if (typeof original !== 'function') return;
    console[level] = function () {
      var args = arguments;
      guard(function () { report(level, joinArgs(args), '', 0); });
      return reflect(original, this, args);
    };
  }
  wrapConsole('error');
  wrapConsole('warn');
  window.addEventListener('error', function (event) {
    guard(function () {
      var target = event.target;
      // A script, stylesheet or image that did not load. That event does not bubble: only the capture phase sees it.
      if (target && target !== window) {
        report('error', 'could not load ' + toText(target.currentSrc || target.src || target.href || ''), '', 0);
        return;
      }
      var text = event.error !== undefined && event.error !== null ? show(event.error) : toText(event.message);
      report('error', text, toText(event.filename || ''), event.lineno);
    });
  }, true);
  window.addEventListener('unhandledrejection', function (event) {
    guard(function () {
      var reason = event.reason;
      var text = show(reason);
      // The stack says where the promise was left, when it is short enough to read.
      var stack = reason && typeof reason.stack === 'string' ? reason.stack : '';
      if (stack.length > 0 && stack.length <= 300) text += '\n' + stack;
      report('error', 'Unhandled promise rejection: ' + text, '', 0);
    });
  });
  window.addEventListener('securitypolicyviolation', function (event) {
    guard(function () {
      var blocked = toText(event.blockedURI || 'inline code');
      report('error', 'blocked by the content policy: ' + toText(event.violatedDirective) + ' ' + blocked,
        toText(event.sourceFile || ''), event.lineNumber);
    });
  }, true);
  })();
"#;

/// The call that hands one reply to the page.
pub fn deliver_script(value: &serde_json::Value) -> String {
    format!("window.{DELIVER}({})", js_string(&serde_json::to_string(value).unwrap_or_default()))
}

/// A JavaScript string literal for `s`. JSON, except U+2028 and U+2029, which end a line in older engines.
pub fn js_string(s: &str) -> String {
    serde_json::to_string(s)
        .unwrap_or_default()
        .replace('\u{2028}', "\\u2028")
        .replace('\u{2029}', "\\u2029")
}

/// `scheme://host[:port]`, as `Url::origin().ascii_serialization()` writes it. Port 0 means the default port. macOS
/// reads the origin of a message this way; Linux takes it from the page.
#[cfg(any(target_os = "macos", test))]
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

/// The app id (hex of 16 bytes) as the data store identifier. Only macOS keys its data stores by it.
#[cfg(any(target_os = "macos", test))]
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
        let script = init_script("https://a.com", None);
        assert!(script.contains("if (location.origin !== \"https://a.com\") return;"));
        assert!(script.contains("window.webkit.messageHandlers.barebone.postMessage"));
        assert!(script.contains(DELIVER));
    }

    #[test]
    fn token_script_posts_only_with_the_token() {
        let token = "0123456789abcdef0123456789abcdef";
        let script = init_script("https://a.com", Some(token));
        assert!(script.contains(&format!("var token = \"{token}\";")));
        assert!(script.contains("postMessage: function (s) { send(token + s); }"));
        // The token is a variable, so no function's source shows it.
        assert_eq!(script.matches(token).count(), 1);
        assert!(script.contains("postMessage.bind(window.webkit.messageHandlers.barebone)"));
    }

    #[test]
    fn only_agent_apps_record_their_errors() {
        let token = "0123456789abcdef0123456789abcdef";
        let site = init_script("https://a.com", Some(token));
        assert!(!site.contains("postLog") && !site.contains("reflect"));
        let agent = init_script("barebone-app://notes", Some(token));
        assert!(agent.contains("function postLog(s) { send(token + s); }"));
        assert!(agent.contains("reflect(original, this, args)"));
        assert!(!agent.contains("__POST__"));
        // The token is still only the one variable.
        assert_eq!(agent.matches(token).count(), 1);
        let mac = init_script("barebone-app://notes", None);
        assert!(mac.contains("function postLog(s) { window.webkit.messageHandlers.barebone.postMessage(s); }"));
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
