//! clipboard.*: the general pasteboard's plain text.
use super::Call;
#[cfg(target_os = "macos")]
use crate::events;
#[cfg(target_os = "macos")]
use std::{collections::HashMap, sync::{atomic::{AtomicBool, Ordering}, Arc, LazyLock, Mutex, MutexGuard}};
use crate::types::{BridgeError, Outcome};

pub fn invoke(call: &Call) -> Outcome {
    match call.method {
        "clipboard.readText" if !call.ui.recent_tap(call.app) => {
            Err(BridgeError::new("not_granted", "Pasting needs a tap in the app first"))
        }
        "clipboard.readText" => read_text(call),
        "clipboard.watchStart" => watch(call),
        "clipboard.watchStop" => {
            release(&call.app.id);
            Ok(serde_json::Value::Null)
        }
        _ => Err(BridgeError::new("unsupported", format!("No clipboard method {}", call.method))),
    }
}

/// The stop flag of each app that watches.
#[cfg(target_os = "macos")]
static WATCHES: LazyLock<Mutex<HashMap<String, Arc<AtomicBool>>>> = LazyLock::new(Default::default);

#[cfg(target_os = "macos")]
fn watches() -> MutexGuard<'static, HashMap<String, Arc<AtomicBool>>> {
    WATCHES.lock().unwrap_or_else(|e| e.into_inner())
}

/// Stops what the app watches. Safe from any thread.
pub fn release(app: &str) {
    #[cfg(target_os = "macos")]
    if let Some(stop) = watches().remove(app) {
        stop.store(true, Ordering::SeqCst);
    }
    #[cfg(target_os = "linux")]
    linux::release(app);
}

/// macOS does not announce a copy, so this looks at the pasteboard's change count twice a second. Text that a password
/// manager marked as secret is reported as a change without text, as on Android.
#[cfg(target_os = "macos")]
fn watch(call: &Call) -> Outcome {
    use objc2_app_kit::{NSPasteboard, NSPasteboardTypeString};
    use objc2_foundation::NSString;
    const MAX_BYTES: usize = 64 * 1024;

    let app = call.app.id.clone();
    let stop = Arc::new(AtomicBool::new(false));
    release(&app);
    watches().insert(app.clone(), stop.clone());
    std::thread::spawn(move || {
        let mut seen = NSPasteboard::generalPasteboard().changeCount();
        while !stop.load(Ordering::SeqCst) {
            std::thread::sleep(std::time::Duration::from_millis(500));
            objc2::rc::autoreleasepool(|_| {
                let board = NSPasteboard::generalPasteboard();
                let count = board.changeCount();
                if count == seen || stop.load(Ordering::SeqCst) {
                    return;
                }
                seen = count;
                let types: Vec<String> =
                    board.types().map(|t| t.iter().map(|t: objc2::rc::Retained<NSString>| t.to_string()).collect()).unwrap_or_default();
                let secret = types.iter().any(|t| t.starts_with("org.nspasteboard.") && !t.ends_with(".source"));
                let text = if secret { None } else { board.stringForType(unsafe { NSPasteboardTypeString }) };
                let text = text.map(|t| {
                    let mut t = t.to_string();
                    t.truncate(t.floor_char_boundary(MAX_BYTES));
                    t
                });
                events::emit(&app, "clipboard.changed", serde_json::json!({ "text": text }));
            });
        }
    });
    Ok(serde_json::Value::Null)
}

#[cfg(target_os = "linux")]
fn watch(call: &Call) -> Outcome {
    linux::watch(call)
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
fn watch(_call: &Call) -> Outcome {
    Err(BridgeError::new("unsupported", "The clipboard is not available on this system"))
}

#[cfg(target_os = "macos")]
fn read_text(call: &Call) -> Outcome {
    use objc2_app_kit::{NSPasteboard, NSPasteboardTypeString};
    use std::sync::mpsc;

    // AppKit is read on the main thread; the job sends the answer back before on_main returns.
    let (tx, rx) = mpsc::channel();
    call.ui.on_main(Box::new(move || {
        let text = NSPasteboard::generalPasteboard()
            .stringForType(unsafe { NSPasteboardTypeString })
            .map(|s| s.to_string());
        let _ = tx.send(text.unwrap_or_default());
    }));
    let text = rx
        .recv()
        .map_err(|_| BridgeError::new("failed", "The pasteboard did not answer"))?;
    Ok(serde_json::json!({ "text": text }))
}

#[cfg(target_os = "linux")]
fn read_text(call: &Call) -> Outcome {
    linux::read_text(call)
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
fn read_text(_call: &Call) -> Outcome {
    Err(BridgeError::new("unsupported", "The clipboard is not available on this system"))
}

/// Linux: GTK's clipboard, used only on the main thread. Its answers come by callback, so no nested main loop runs
/// and a worker waits on a channel with a timeout.
#[cfg(target_os = "linux")]
mod linux {
    use crate::{events, types::{BridgeError, Outcome}};
    use crate::modules::Call;
    use gtk::{gdk, glib, prelude::*};
    use serde_json::{json, Value};
    use std::{collections::HashMap, sync::{mpsc, LazyLock, Mutex, MutexGuard}, time::Duration};

    const MAX_BYTES: usize = 64 * 1024;
    const WAIT: Duration = Duration::from_secs(10);
    /// Set by password managers (KeePassXC, KDE) on a copy of a secret. Its value `secret` means "do not show it".
    const SECRET_HINT: &str = "x-kde-passwordManagerHint";

    /// A clipboard and the handler on it. GTK objects must only be touched on the main thread, so this is only moved
    /// there (in `release`), never read on another thread.
    struct MainOnly<T>(T);

    // Safety: the wrapped GTK objects are used only inside `glib::MainContext::invoke` on the main thread, and a
    // reference count may be dropped from any thread.
    unsafe impl<T> Send for MainOnly<T> {}

    type Watch = MainOnly<(gtk::Clipboard, glib::SignalHandlerId)>;

    static WATCHES: LazyLock<Mutex<HashMap<String, Watch>>> = LazyLock::new(Default::default);

    fn watches() -> MutexGuard<'static, HashMap<String, Watch>> {
        WATCHES.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Disconnects the app's handler on the main thread. GTK does not announce a copy until the app has focus on
    /// Wayland, so a watch only sees copies made while the window is in front; that is the desktop's rule.
    pub fn release(app: &str) {
        if let Some(held) = watches().remove(app) {
            glib::MainContext::default().invoke(move || {
                let (clipboard, id) = held.take();
                clipboard.disconnect(id);
            });
        }
    }

    impl<T> MainOnly<T> {
        fn take(self) -> T {
            self.0
        }
    }

    /// The default clipboard, on the main thread.
    fn board() -> Option<gtk::Clipboard> {
        gdk::Display::default().and_then(|display| gtk::Clipboard::default(&display))
    }

    /// Returns a secret too, on purpose: a read follows a real tap, so the user is pasting it themselves; the watch omits it.
    pub fn read_text(call: &Call) -> Outcome {
        let (tx, rx) = mpsc::channel::<Option<String>>();
        call.ui.on_main(Box::new(move || match board() {
            // The job only starts the request; GTK answers in a later pass of the main loop.
            Some(clipboard) => clipboard.request_text(move |_, text| {
                let _ = tx.send(Some(text.map(|t| t.to_string()).unwrap_or_default()));
            }),
            None => {
                let _ = tx.send(None);
            }
        }));
        match rx.recv_timeout(WAIT) {
            Ok(Some(text)) => Ok(json!({ "text": text })),
            Ok(None) => Err(BridgeError::new("unavailable", "There is no clipboard on this computer")),
            Err(_) => Err(BridgeError::new("failed", "The clipboard did not answer in time")),
        }
    }

    pub fn watch(call: &Call) -> Outcome {
        release(&call.app.id);
        let app = call.app.id.clone();
        let (tx, rx) = mpsc::channel::<Option<Watch>>();
        call.ui.on_main(Box::new(move || {
            let made = board().map(|clipboard| {
                let for_handler = app.clone();
                let id = clipboard.connect_owner_change(move |board, _| changed(board, for_handler.clone()));
                MainOnly((clipboard, id))
            });
            let _ = tx.send(made);
        }));
        match rx.recv_timeout(WAIT) {
            Ok(Some(made)) => {
                watches().insert(call.app.id.clone(), made);
                Ok(Value::Null)
            }
            Ok(None) => Err(BridgeError::new("unavailable", "There is no clipboard on this computer")),
            Err(_) => Err(BridgeError::new("failed", "The clipboard did not answer in time")),
        }
    }

    /// Runs on the main thread when the owner of the clipboard changes. Each answer comes by callback.
    fn changed(board: &gtk::Clipboard, app: String) {
        let text_board = board.clone();
        board.request_contents(&gdk::Atom::intern(SECRET_HINT), move |_, hint| {
            if hint.text().is_some_and(|h| h.as_str() == "secret") {
                events::emit(&app, "clipboard.changed", json!({ "text": null }));
                return;
            }
            text_board.request_text(move |_, text| {
                let text = text.map(|t| {
                    let mut t = t.to_string();
                    t.truncate(t.floor_char_boundary(MAX_BYTES));
                    t
                });
                events::emit(&app, "clipboard.changed", json!({ "text": text }));
            });
        });
    }
}
