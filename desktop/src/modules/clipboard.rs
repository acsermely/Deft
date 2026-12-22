//! clipboard.*: the general pasteboard's plain text.
use super::Call;
use crate::types::{BridgeError, Outcome};

pub fn invoke(call: &Call) -> Outcome {
    match call.method {
        "clipboard.readText" if !call.ui.recent_tap(call.app) => {
            Err(BridgeError::new("not_granted", "Pasting needs a tap in the app first"))
        }
        "clipboard.readText" => read_text(call),
        _ => Err(BridgeError::new("unsupported", format!("No clipboard method {}", call.method))),
    }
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
