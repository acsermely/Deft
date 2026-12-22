//! notifications.*: system notifications through UNUserNotificationCenter (macOS only in this build).
//! Every id is stored as "<app id>:<id>", so an app only ever sees and changes its own notifications.
use super::Call;
use crate::types::{BridgeError, Outcome};
use serde_json::{Map, Value};

const POST_ARGS: &[&str] = &["title", "body", "id", "silent"];
const UPDATE_ARGS: &[&str] = &["id", "title", "body", "silent"];
const ID_ARGS: &[&str] = &["id"];

pub fn invoke(call: &Call) -> Outcome {
    let allowed: &[&str] = match call.method {
        "notifications.post" => POST_ARGS,
        "notifications.update" => UPDATE_ARGS,
        "notifications.cancel" => ID_ARGS,
        "notifications.list" => &[],
        _ => return Err(BridgeError::new("unsupported", format!("No notifications method {}", call.method))),
    };
    refuse_unsupported_args(call.args, allowed)?;
    run(call)
}

/// Refuses an argument this build does not do, naming it, rather than ignoring it.
fn refuse_unsupported_args(args: &Map<String, Value>, allowed: &[&str]) -> Result<(), BridgeError> {
    match args.keys().find(|key| !allowed.contains(&key.as_str())) {
        Some(key) => Err(BridgeError::new(
            "unsupported",
            format!("The notifications argument \"{key}\" is not supported on desktop yet"),
        )),
        None => Ok(()),
    }
}

/// Shows the macOS notification question if it was never answered.
pub fn ask_system() -> Result<(), BridgeError> {
    #[cfg(target_os = "macos")]
    mac::ask_system()?;
    Ok(())
}

#[cfg(not(target_os = "macos"))]
fn run(_call: &Call) -> Outcome {
    Err(BridgeError::new("unsupported", "Notifications are only available on macOS in this build"))
}

#[cfg(target_os = "macos")]
fn run(call: &Call) -> Outcome {
    mac::run(call)
}

#[cfg(target_os = "macos")]
mod mac {
    use super::super::Call;
    use crate::types::{BridgeError, Outcome};
    use block2::RcBlock;
    use objc2::runtime::Bool;
    use objc2_foundation::{NSArray, NSBundle, NSError, NSString};
    use objc2_user_notifications::{
        UNAuthorizationOptions, UNMutableNotificationContent, UNNotification, UNNotificationRequest,
        UNNotificationSound, UNUserNotificationCenter,
    };
    use serde_json::{json, Map, Value};
    use std::ptr::NonNull;
    use std::sync::atomic::{AtomicU64, Ordering};
    use std::sync::mpsc;
    use std::time::{Duration, SystemTime, UNIX_EPOCH};

    const AUTH_TIMEOUT: Duration = Duration::from_secs(60);
    const WAIT: Duration = Duration::from_secs(10);

    pub fn run(call: &Call) -> Outcome {
        // The center crashes when the process is not inside an app bundle, so check before touching it.
        require_bundle(NSBundle::mainBundle().bundleIdentifier().map(|s| s.to_string()))?;
        let center = UNUserNotificationCenter::currentNotificationCenter();
        let app_id = call.app.id.as_str();
        match call.method {
            "notifications.post" => {
                let id = if call.args.contains_key("id") { text_arg(call.args, "id")?.to_string() } else { new_id() };
                post(call, &center, &id)
            }
            "notifications.update" => post(call, &center, text_arg(call.args, "id")?),
            "notifications.cancel" => cancel(&center, app_id, text_arg(call.args, "id")?),
            "notifications.list" => list(&center, app_id),
            _ => Err(BridgeError::new("unsupported", format!("No notifications method {}", call.method))),
        }
    }

    pub fn ask_system() -> Result<(), BridgeError> {
        require_bundle(NSBundle::mainBundle().bundleIdentifier().map(|s| s.to_string()))?;
        authorize(&UNUserNotificationCenter::currentNotificationCenter())
    }

    fn post(call: &Call, center: &UNUserNotificationCenter, id: &str) -> Outcome {
        let title = text_arg(call.args, "title")?;
        let body = text_arg(call.args, "body")?;
        let silent = bool_arg(call.args, "silent")?;
        authorize(center)?;

        let content = UNMutableNotificationContent::new();
        content.setTitle(&NSString::from_str(title));
        content.setBody(&NSString::from_str(body));
        // The subtitle says which web app posted it.
        content.setSubtitle(&NSString::from_str(&call.app.name));
        if !silent {
            let sound = UNNotificationSound::defaultSound();
            content.setSound(Some(&sound));
        }
        let system = NSString::from_str(&system_id(&call.app.id, id));
        let request = UNNotificationRequest::requestWithIdentifier_content_trigger(&system, &content, None);

        let (tx, rx) = mpsc::channel::<Option<String>>();
        let done = RcBlock::new(move |err: *mut NSError| {
            let message = unsafe { err.as_ref() }.map(|e| e.localizedDescription().to_string());
            let _ = tx.send(message);
        });
        center.addNotificationRequest_withCompletionHandler(&request, Some(&*done));
        match rx.recv_timeout(WAIT) {
            Ok(None) => Ok(json!({ "id": id })),
            Ok(Some(message)) => Err(BridgeError::new("failed", message)),
            Err(_) => Err(BridgeError::new("failed", "The system did not confirm the notification")),
        }
    }

    /// Asks for alert and sound. The system shows its question once; later asks return at once.
    fn authorize(center: &UNUserNotificationCenter) -> Result<(), BridgeError> {
        let (tx, rx) = mpsc::channel::<bool>();
        let asked = RcBlock::new(move |granted: Bool, _err: *mut NSError| {
            let _ = tx.send(granted.as_bool());
        });
        let options = UNAuthorizationOptions::Alert | UNAuthorizationOptions::Sound;
        center.requestAuthorizationWithOptions_completionHandler(options, &*asked);
        match rx.recv_timeout(AUTH_TIMEOUT) {
            Ok(true) => Ok(()),
            Ok(false) => Err(BridgeError::new(
                "os_permission_missing",
                "Notifications are off for Barebone in System Settings",
            )),
            Err(_) => Err(BridgeError::new("failed", "The system did not answer the notification question")),
        }
    }

    fn cancel(center: &UNUserNotificationCenter, app_id: &str, id: &str) -> Outcome {
        let system = NSString::from_str(&system_id(app_id, id));
        let ids = NSArray::from_slice(&[&*system]);
        center.removeDeliveredNotificationsWithIdentifiers(&ids);
        center.removePendingNotificationRequestsWithIdentifiers(&ids);
        Ok(Value::Null)
    }

    /// The delivered notifications of this app only, with their own ids.
    fn list(center: &UNUserNotificationCenter, app_id: &str) -> Outcome {
        let (tx, rx) = mpsc::channel::<Vec<String>>();
        let done = RcBlock::new(move |delivered: NonNull<NSArray<UNNotification>>| {
            let system_ids: Vec<String> = unsafe { delivered.as_ref() }
                .iter()
                .map(|n| n.request().identifier().to_string())
                .collect();
            let _ = tx.send(system_ids);
        });
        center.getDeliveredNotificationsWithCompletionHandler(&*done);
        let system_ids = rx
            .recv_timeout(WAIT)
            .map_err(|_| BridgeError::new("failed", "The system did not list the notifications"))?;
        let ids: Vec<String> = system_ids
            .iter()
            .filter_map(|s| own_id(app_id, s))
            .map(str::to_string)
            .collect();
        Ok(json!(ids))
    }

    fn system_id(app_id: &str, id: &str) -> String {
        format!("{app_id}:{id}")
    }

    /// The app's own id for a system identifier, or None for any other app's notification.
    fn own_id<'a>(app_id: &str, system: &'a str) -> Option<&'a str> {
        system.strip_prefix(app_id)?.strip_prefix(':')
    }

    fn require_bundle(bundle_id: Option<String>) -> Result<(), BridgeError> {
        match bundle_id {
            Some(_) => Ok(()),
            None => Err(BridgeError::new("unavailable", "Notifications need the Barebone app bundle")),
        }
    }

    fn new_id() -> String {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let nanos = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_nanos());
        format!("{nanos:x}-{}", NEXT.fetch_add(1, Ordering::Relaxed))
    }

    fn text_arg<'a>(args: &'a Map<String, Value>, key: &str) -> Result<&'a str, BridgeError> {
        args.get(key)
            .and_then(Value::as_str)
            .ok_or_else(|| BridgeError::new("invalid_args", format!("{key} must be a string")))
    }

    fn bool_arg(args: &Map<String, Value>, key: &str) -> Result<bool, BridgeError> {
        match args.get(key) {
            None => Ok(false),
            Some(value) => value
                .as_bool()
                .ok_or_else(|| BridgeError::new("invalid_args", format!("{key} must be a boolean"))),
        }
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn system_ids_are_prefixed_and_only_own_ids_come_back() {
            assert_eq!(system_id("abc", "n1"), "abc:n1");
            assert_eq!(own_id("abc", "abc:n1"), Some("n1"));
            assert_eq!(own_id("abc", "xyz:n1"), None);
            // A shorter app id must not match a longer one that starts with it.
            assert_eq!(own_id("ab", "abc:n1"), None);
        }

        #[test]
        fn no_bundle_is_refused_with_a_clear_message() {
            let err = require_bundle(None).unwrap_err();
            assert_eq!(err.code, "unavailable");
            assert_eq!(err.message, "Notifications need the Barebone app bundle");
            assert!(require_bundle(Some("app.barebone.desktop".into())).is_ok());
        }

        #[test]
        fn generated_ids_differ() {
            assert_ne!(new_id(), new_id());
        }

        #[test]
        fn wrong_argument_types_are_invalid() {
            let args: Map<String, Value> = serde_json::from_str(r#"{"title": 3, "silent": "yes"}"#).unwrap();
            assert_eq!(text_arg(&args, "title").unwrap_err().code, "invalid_args");
            assert_eq!(bool_arg(&args, "silent").unwrap_err().code, "invalid_args");
            assert!(!bool_arg(&args, "missing").unwrap());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn args(json: &str) -> Map<String, Value> {
        serde_json::from_str(json).unwrap()
    }

    #[test]
    fn unsupported_arguments_are_named_not_ignored() {
        let err = refuse_unsupported_args(&args(r#"{"title": "a", "actions": []}"#), POST_ARGS).unwrap_err();
        assert_eq!(err.code, "unsupported");
        assert!(err.message.contains("\"actions\""), "{}", err.message);
    }

    #[test]
    fn supported_arguments_pass() {
        assert!(refuse_unsupported_args(&args(r#"{"title": "a", "body": "b", "silent": true}"#), POST_ARGS).is_ok());
        assert!(refuse_unsupported_args(&args(r#"{"id": "x"}"#), ID_ARGS).is_ok());
        assert!(refuse_unsupported_args(&args(r#"{"reply": {}}"#), UPDATE_ARGS).is_err());
    }
}
