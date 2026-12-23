//! display.*, pip.* and foreground.*: what the app's window and the Mac's screen do.
use super::{holds, invalid, text, Call};
use crate::types::{BridgeError, Outcome, WindowJob};
use serde_json::{json, Value};

pub fn invoke(call: &Call) -> Outcome {
    let window = |job| match call.ui.window(call.app, job) {
        true => Ok(Value::Null),
        false => Err(BridgeError::new("unavailable", "The app is not on the screen")),
    };
    match call.method {
        "display.keepScreenOn" => {
            awake::set(&call.app.id, call.args.get("on") == Some(&json!(true)))?;
            Ok(Value::Null)
        }
        "display.print" => window(WindowJob::Print),
        "pip.enter" => {
            let aspect = call.args.get("aspect").and_then(Value::as_str).unwrap_or("16:9");
            window(WindowJob::Pip(aspect_of(aspect).ok_or_else(|| invalid("aspect must look like 16:9"))?))
        }
        "foreground.start" => {
            let kind = text(call.args, "type")?;
            let needs = match kind {
                "location" => Some("location"),
                "microphone" => Some("microphone"),
                "mediaPlayback" | "dataSync" | "connectedDevice" => None,
                _ => return Err(invalid("type must be location, microphone, connectedDevice, mediaPlayback or dataSync")),
            };
            if let Some(cap) = needs.filter(|cap| !holds(call, cap)) {
                return Err(BridgeError::new("not_granted", format!("This type needs {cap}")));
            }
            window(WindowJob::KeepRunning(true))
        }
        // Android shows the title in its notification. Here the Dock icon says that the app is running.
        "foreground.update" => Ok(Value::Null),
        "foreground.stop" => window(WindowJob::KeepRunning(false)),
        "foreground.visible" => Ok(json!({ "visible": call.ui.window(call.app, WindowJob::IsFront) })),
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

pub fn release(app: &str) {
    let _ = awake::set(app, false);
}

/// `16:9` as width over height, between 1:2.39 and 2.39:1 as on Android.
fn aspect_of(text: &str) -> Option<f64> {
    let (w, h) = text.split_once(':')?;
    let (w, h): (f64, f64) = (w.trim().parse().ok()?, h.trim().parse().ok()?);
    let aspect = w / h;
    (w > 0.0 && h > 0.0 && (1.0 / 2.39..=2.39).contains(&aspect)).then_some(aspect)
}

/// Power assertions: the display stays on while an app holds one.
#[cfg(target_os = "macos")]
mod awake {
    use crate::types::BridgeError;
    use objc2_foundation::{ns_string, NSString};
    use std::{collections::HashMap, sync::{LazyLock, Mutex}};

    #[link(name = "IOKit", kind = "framework")]
    extern "C" {
        fn IOPMAssertionCreateWithName(kind: *const NSString, level: u32, name: *const NSString, id: *mut u32) -> i32;
        fn IOPMAssertionRelease(id: u32) -> i32;
    }

    static HELD: LazyLock<Mutex<HashMap<String, u32>>> = LazyLock::new(Default::default);

    pub fn set(app: &str, on: bool) -> Result<(), BridgeError> {
        let mut held = HELD.lock().unwrap_or_else(|e| e.into_inner());
        if !on {
            if let Some(id) = held.remove(app) {
                unsafe { IOPMAssertionRelease(id) };
            }
        } else if !held.contains_key(app) {
            let mut id = 0;
            // NSString and CFString are the same object. 255 = on.
            let done = unsafe {
                IOPMAssertionCreateWithName(
                    ns_string!("PreventUserIdleDisplaySleep"), 255, ns_string!("A Barebone app keeps the screen on"), &mut id,
                )
            };
            if done != 0 {
                return Err(BridgeError::new("failed", "The screen could not be kept on"));
            }
            held.insert(app.into(), id);
        }
        Ok(())
    }
}

#[cfg(not(target_os = "macos"))]
mod awake {
    use crate::types::BridgeError;

    pub fn set(_: &str, _: bool) -> Result<(), BridgeError> { Ok(()) }
}

#[cfg(test)]
mod tests {
    use super::aspect_of;

    #[test]
    fn aspects() {
        assert_eq!(aspect_of("4:2"), Some(2.0));
        for bad in ["", "16", "0:1", "1:0", "a:b", "10:1", "-1:-1"] {
            assert_eq!(aspect_of(bad), None, "{bad}");
        }
    }
}
