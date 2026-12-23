//! clipboard.*: the general pasteboard's plain text.
use super::Call;
#[cfg(target_os = "macos")]
use crate::events;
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
static WATCHES: LazyLock<Mutex<HashMap<String, Arc<AtomicBool>>>> = LazyLock::new(Default::default);

fn watches() -> MutexGuard<'static, HashMap<String, Arc<AtomicBool>>> {
    WATCHES.lock().unwrap_or_else(|e| e.into_inner())
}

pub fn release(app: &str) {
    if let Some(stop) = watches().remove(app) {
        stop.store(true, Ordering::SeqCst);
    }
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

#[cfg(not(target_os = "macos"))]
fn watch(_call: &Call) -> Outcome {
    Err(BridgeError::new("unsupported", "The clipboard is only available on macOS in this build"))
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

#[cfg(not(target_os = "macos"))]
fn read_text(_call: &Call) -> Outcome {
    Err(BridgeError::new("unsupported", "The clipboard is only available on macOS in this build"))
}
