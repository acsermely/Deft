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

/// Linux: the screen saver's inhibit call, or GNOME's session manager when there is no screen saver service. An
/// inhibition lasts as long as the D-Bus connection that asked for it, so it is made on the shared session bus.
#[cfg(target_os = "linux")]
mod awake {
    use crate::{modules::notifications::session_bus, types::BridgeError};
    use std::{collections::HashMap, sync::{Mutex, MutexGuard}};
    use zbus::blocking::{Connection, Proxy};

    const REASON: &str = "A Barebone app keeps the screen on";
    /// GNOME's inhibit flag for idle: the screen does not blank or lock while it is set.
    const IDLE: u32 = 8;
    /// Destination, object path and interface of each service that can inhibit.
    const SCREEN_SAVER: (&str, &str, &str) =
        ("org.freedesktop.ScreenSaver", "/org/freedesktop/ScreenSaver", "org.freedesktop.ScreenSaver");
    const SESSION: (&str, &str, &str) =
        ("org.gnome.SessionManager", "/org/gnome/SessionManager", "org.gnome.SessionManager");

    fn named(
        bus: &Connection,
        (dest, path, iface): (&'static str, &'static str, &'static str),
    ) -> zbus::Result<Proxy<'static>> {
        Proxy::new(bus, dest, path, iface)
    }

    /// Which service gave an app its inhibition; its release goes to the same one.
    enum Held {
        ScreenSaver(u32),
        Session(u32),
    }

    static HELD: Mutex<Option<HashMap<String, Held>>> = Mutex::new(None);

    fn held() -> MutexGuard<'static, Option<HashMap<String, Held>>> {
        HELD.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn set(app: &str, on: bool) -> Result<(), BridgeError> {
        let mut held = held();
        let map = held.get_or_insert_with(HashMap::new);
        if !on {
            if let Some(which) = map.remove(app) {
                // The release is a bus call, which waits for its answer; the caller may be the main thread.
                std::thread::spawn(move || {
                    if let Ok(bus) = session_bus() {
                        uninhibit(&bus, which);
                    }
                });
            }
            return Ok(());
        }
        if map.contains_key(app) {
            return Ok(());
        }
        let which = inhibit(&session_bus()?)?;
        map.insert(app.into(), which);
        Ok(())
    }

    fn inhibit(bus: &Connection) -> Result<Held, BridgeError> {
        let screen = named(bus, SCREEN_SAVER).and_then(|p| p.call::<_, _, u32>("Inhibit", &("Barebone", REASON)));
        if let Ok(cookie) = screen {
            return Ok(Held::ScreenSaver(cookie));
        }
        let session =
            named(bus, SESSION).and_then(|p| p.call::<_, _, u32>("Inhibit", &("Barebone", 0u32, REASON, IDLE)));
        match session {
            Ok(cookie) => Ok(Held::Session(cookie)),
            Err(_) => Err(BridgeError::new("unavailable", "This desktop would not keep the screen on")),
        }
    }

    fn uninhibit(bus: &Connection, which: Held) {
        let _ = match which {
            Held::ScreenSaver(cookie) => {
                named(bus, SCREEN_SAVER).and_then(|p| p.call::<_, _, ()>("UnInhibit", &(cookie,)))
            }
            Held::Session(cookie) => {
                named(bus, SESSION).and_then(|p| p.call::<_, _, ()>("Uninhibit", &(cookie,)))
            }
        };
    }
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
mod awake {
    use crate::types::BridgeError;

    pub fn set(_: &str, on: bool) -> Result<(), BridgeError> {
        if on {
            Err(BridgeError::new("unsupported", "Keeping the screen on is not available on this system"))
        } else {
            Ok(())
        }
    }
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

/// Live test of the desktop's inhibit call. It keeps the screen on for a moment and then lets go.
#[cfg(all(test, target_os = "linux"))]
mod live {
    #[test]
    #[ignore = "takes a real screen inhibition on the session bus, then releases it"]
    fn inhibit_and_release() {
        super::awake::set("barebone-live-test", true).expect("the desktop keeps the screen on");
        super::awake::set("barebone-live-test", false).expect("the inhibition is let go");
        // The release runs on its own thread; give it time to reach the desktop.
        std::thread::sleep(std::time::Duration::from_millis(800));
    }
}
