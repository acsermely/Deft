//! notifications.*: system notifications through UNUserNotificationCenter (macOS only in this build).
//! Every id is stored as "<app id>:<id>", so an app only ever sees and changes its own notifications.
use super::Call;
use crate::types::{BridgeError, Outcome};
use serde_json::{Map, Value};

const POST_ARGS: &[&str] = &["title", "body", "id", "silent", "url", "actions", "reply", "group"];
const ID_ARGS: &[&str] = &["id"];

pub fn invoke(call: &Call) -> Outcome {
    let allowed: &[&str] = match call.method {
        "notifications.post" | "notifications.update" => POST_ARGS,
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

/// Listens for what the user does with a notification. macOS wants this before the app has finished starting.
pub fn start() {
    #[cfg(target_os = "macos")]
    mac::start();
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

#[cfg(not(target_os = "macos"))]
pub(super) mod mac {
    use super::super::Call;
    use crate::types::{BridgeError, Outcome};

    fn no<T>() -> Result<T, BridgeError> { Err(BridgeError::new("unsupported", "Alarms are only on macOS in this build")) }
    pub fn schedule(_: &Call, _: &str, _: &str, _: Option<&str>, _: f64) -> Result<String, BridgeError> { no() }
    pub fn unschedule(_: &str, _: &str) -> Result<(), BridgeError> { no() }
    pub fn scheduled(_: &str) -> Outcome { no() }
}

#[cfg(target_os = "macos")]
pub(super) mod mac {
    use super::super::Call;
    use crate::{events, types::{BridgeError, Outcome}};
    use block2::RcBlock;
    use objc2::{define_class, msg_send, rc::Retained, runtime::{Bool, NSObject, ProtocolObject}, AnyThread};
    use objc2_foundation::{
        ns_string, NSArray, NSBundle, NSCalendar, NSCalendarUnit, NSDate, NSDictionary, NSError, NSObjectProtocol, NSSet, NSString,
        NSUserDefaults,
    };
    use objc2_user_notifications::{
        UNAuthorizationOptions, UNCalendarNotificationTrigger, UNMutableNotificationContent, UNNotification,
        UNNotificationAction, UNNotificationActionOptions, UNNotificationCategory, UNNotificationCategoryOptions,
        UNNotificationDefaultActionIdentifier, UNNotificationDismissActionIdentifier, UNNotificationPresentationOptions,
        UNNotificationRequest, UNNotificationResponse, UNNotificationSound, UNTextInputNotificationAction,
        UNTextInputNotificationResponse, UNUserNotificationCenter, UNUserNotificationCenterDelegate,
    };
    use serde_json::{json, Map, Value};
    use sha2::{Digest, Sha256};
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
        if let Some(group) = call.args.get("group").and_then(Value::as_str) {
            content.setThreadIdentifier(&NSString::from_str(group));
        }
        let system = system_id(&call.app.id, id);
        remember(&content, &json!({ "url": call.args.get("url") }));
        set_buttons(center, &content, call.args)?;
        let system = NSString::from_str(&system);
        let request = UNNotificationRequest::requestWithIdentifier_content_trigger(&system, &content, None);
        add(center, &request)?;
        Ok(json!({ "id": id }))
    }

    fn add(center: &UNUserNotificationCenter, request: &UNNotificationRequest) -> Result<(), BridgeError> {
        let (tx, rx) = mpsc::channel::<Option<String>>();
        let done = RcBlock::new(move |err: *mut NSError| {
            let message = unsafe { err.as_ref() }.map(|e| e.localizedDescription().to_string());
            let _ = tx.send(message);
        });
        center.addNotificationRequest_withCompletionHandler(request, Some(&*done));
        match rx.recv_timeout(WAIT) {
            Ok(None) => Ok(()),
            Ok(Some(message)) => Err(BridgeError::new("failed", message)),
            Err(_) => Err(BridgeError::new("failed", "The system did not confirm the notification")),
        }
    }

    /// What the page wants back later travels with the notification as JSON text.
    fn remember(content: &UNMutableNotificationContent, what: &Value) {
        let info = NSDictionary::from_retained_objects(&[ns_string!("barebone")], &[NSString::from_str(&what.to_string())]);
        unsafe { content.setUserInfo(info.cast_unchecked()) };
    }

    fn remembered(request: &UNNotificationRequest) -> Value {
        let text = request.content().userInfo().objectForKey(ns_string!("barebone"));
        let text = text.and_then(|t| t.downcast::<NSString>().ok()).map(|t| t.to_string());
        text.and_then(|t| serde_json::from_str(&t).ok()).unwrap_or(Value::Null)
    }

    /// Buttons belong to a "category" in macOS, which also makes it report a dismissal. macOS keeps every category, so
    /// notifications with the same buttons share one.
    fn set_buttons(
        center: &UNUserNotificationCenter,
        content: &UNMutableNotificationContent,
        args: &Map<String, Value>,
    ) -> Result<(), BridgeError> {
        let mut buttons: Vec<Retained<UNNotificationAction>> = Vec::new();
        let actions = args.get("actions").and_then(Value::as_array);
        if actions.is_some_and(|a| a.len() > 3) {
            return Err(BridgeError::new("invalid_args", "At most 3 actions"));
        }
        for action in actions.into_iter().flatten() {
            let text = |key: &str| action.get(key).and_then(Value::as_str).filter(|t| !t.is_empty());
            let (Some(id), Some(title)) = (text("id"), text("title")) else {
                return Err(BridgeError::new("invalid_args", "Each action needs an id and a title"));
            };
            let open = action.get("open") == Some(&json!(true));
            let options = if open { UNNotificationActionOptions::Foreground } else { UNNotificationActionOptions::empty() };
            buttons.push(UNNotificationAction::actionWithIdentifier_title_options(
                &NSString::from_str(id), &NSString::from_str(title), options,
            ));
        }
        if let Some(reply) = args.get("reply").filter(|r| !r.is_null()) {
            let text = |key: &str, or: &str| NSString::from_str(reply.get(key).and_then(Value::as_str).unwrap_or(or));
            let title = text("title", "Reply");
            let button = UNTextInputNotificationAction::actionWithIdentifier_title_options_textInputButtonTitle_textInputPlaceholder(
                &text("actionId", "reply"), &title, UNNotificationActionOptions::empty(), &title, &text("label", ""),
            );
            buttons.push(Retained::into_super(button));
        }
        let id = NSString::from_str(&category(args));
        let ours = UNNotificationCategory::categoryWithIdentifier_actions_intentIdentifiers_options(
            &id, &NSArray::from_retained_slice(&buttons), &NSArray::new(), UNNotificationCategoryOptions::CustomDismissAction,
        );
        // The set replaces the one before, so two posts at once must take turns.
        static TURN: std::sync::Mutex<()> = std::sync::Mutex::new(());
        let _turn = TURN.lock().unwrap_or_else(|e| e.into_inner());
        let (tx, rx) = mpsc::channel();
        let own = id.clone();
        let setting = UNUserNotificationCenter::currentNotificationCenter();
        let got = RcBlock::new(move |have: NonNull<NSSet<UNNotificationCategory>>| {
            let mut all = unsafe { have.as_ref() }.to_vec();
            if all.iter().all(|c| c.identifier() != own) {
                all.push(ours.clone());
                setting.setNotificationCategories(&NSSet::from_retained_slice(&all));
            }
            let _ = tx.send(());
        });
        center.getNotificationCategoriesWithCompletionHandler(&got);
        let _ = rx.recv_timeout(WAIT);
        content.setCategoryIdentifier(&id);
        Ok(())
    }

    /// Named after its buttons.
    fn category(args: &Map<String, Value>) -> String {
        let buttons = json!([args.get("actions"), args.get("reply")]).to_string();
        Sha256::digest(buttons.as_bytes()).iter().take(16).map(|b| format!("{b:02x}")).collect()
    }

    // ---- alarms ----

    /// Alarms are the ids with `#`, so that an app's notifications and its alarms stay apart.
    fn alarm_id(app_id: &str, id: &str) -> String {
        format!("{app_id}#{id}")
    }

    fn center() -> Result<Retained<UNUserNotificationCenter>, BridgeError> {
        require_bundle(NSBundle::mainBundle().bundleIdentifier().map(|s| s.to_string()))?;
        Ok(UNUserNotificationCenter::currentNotificationCenter())
    }

    pub fn schedule(call: &Call, title: &str, body: &str, url: Option<&str>, at: f64) -> Result<String, BridgeError> {
        let center = center()?;
        authorize(&center)?;
        let id = new_id();
        let content = UNMutableNotificationContent::new();
        content.setTitle(&NSString::from_str(title));
        content.setBody(&NSString::from_str(body));
        content.setSound(Some(&UNNotificationSound::defaultSound()));
        let system = alarm_id(&call.app.id, &id);
        let mut about = json!({ "id": id, "title": title, "body": body, "triggerAt": at });
        if let Some(url) = url {
            about["url"] = json!(url);
        }
        remember(&content, &about);
        // A time that is over or due now: in a second, as macOS drops the ones in the past.
        let soonest = NSDate::now().timeIntervalSince1970() + 1.0;
        let date = NSDate::dateWithTimeIntervalSince1970((at / 1000.0).max(soonest).ceil());
        let units = NSCalendarUnit::Year | NSCalendarUnit::Month | NSCalendarUnit::Day
            | NSCalendarUnit::Hour | NSCalendarUnit::Minute | NSCalendarUnit::Second;
        let when = NSCalendar::currentCalendar().components_fromDate(units, &date);
        let trigger = UNCalendarNotificationTrigger::triggerWithDateMatchingComponents_repeats(&when, false);
        let request = UNNotificationRequest::requestWithIdentifier_content_trigger(
            &NSString::from_str(&system), &content, Some(&trigger),
        );
        add(&center, &request)?;
        Ok(id)
    }

    pub fn unschedule(app_id: &str, id: &str) -> Result<(), BridgeError> {
        let center = center()?;
        let ids = NSArray::from_retained_slice(&[NSString::from_str(&alarm_id(app_id, id))]);
        center.removePendingNotificationRequestsWithIdentifiers(&ids);
        center.removeDeliveredNotificationsWithIdentifiers(&ids);
        Ok(())
    }

    pub fn scheduled(app_id: &str) -> Outcome {
        let center = center()?;
        let start = alarm_id(app_id, "");
        let (tx, rx) = mpsc::channel::<Vec<Value>>();
        let got = RcBlock::new(move |all: NonNull<NSArray<UNNotificationRequest>>| {
            let own = unsafe { all.as_ref() }.iter().filter(|r| r.identifier().to_string().starts_with(&start));
            let _ = tx.send(own.map(|r| remembered(&r)).collect());
        });
        center.getPendingNotificationRequestsWithCompletionHandler(&got);
        rx.recv_timeout(WAIT).map(Value::Array).map_err(|_| BridgeError::new("failed", "The system did not list the alarms"))
    }

    // ---- what the user does ----

    /// The app and the page's own id of a system identifier, and whether it is an alarm.
    fn parts(system: &str) -> Option<(&str, &str, bool)> {
        let (app, rest) = system.split_at_checked(32)?;
        match rest.split_at_checked(1)? {
            (":", id) => Some((app, id, false)),
            ("#", id) => Some((app, id, true)),
            _ => None,
        }
    }

    const TOLD: &str = "barebone.alarmsTold";

    /// Tells the page about an alarm once: when it goes off while the app runs, or else when the app opens next.
    fn fired(request: &UNNotificationRequest) {
        let system = request.identifier().to_string();
        let Some((app, _, true)) = parts(&system) else { return };
        let defaults = NSUserDefaults::standardUserDefaults();
        let key = NSString::from_str(TOLD);
        let told = defaults.stringForKey(&key).map(|t| t.to_string()).unwrap_or_default();
        let mut told: Vec<&str> = told.split(' ').filter(|t| !t.is_empty()).collect();
        if told.contains(&system.as_str()) {
            return;
        }
        told.push(&system);
        let told = told[told.len().saturating_sub(200)..].join(" ");
        unsafe { defaults.setObject_forKey(Some(&NSString::from_str(&told)), &key) };
        events::emit(app, "alarms.fired", remembered(request));
    }

    define_class!(
        #[unsafe(super(NSObject))]
        struct Listener;

        unsafe impl NSObjectProtocol for Listener {}

        unsafe impl UNUserNotificationCenterDelegate for Listener {
            /// Shown also while the app is in front.
            #[unsafe(method(userNotificationCenter:willPresentNotification:withCompletionHandler:))]
            fn will_present(
                &self,
                _: &UNUserNotificationCenter,
                notification: &UNNotification,
                done: &block2::DynBlock<dyn Fn(UNNotificationPresentationOptions)>,
            ) {
                fired(&notification.request());
                done.call((UNNotificationPresentationOptions::Banner
                    | UNNotificationPresentationOptions::List
                    | UNNotificationPresentationOptions::Sound,));
            }

            #[unsafe(method(userNotificationCenter:didReceiveNotificationResponse:withCompletionHandler:))]
            fn did_receive(
                &self,
                _: &UNUserNotificationCenter,
                response: &UNNotificationResponse,
                done: &block2::DynBlock<dyn Fn()>,
            ) {
                let request = response.notification().request();
                let system = request.identifier().to_string();
                if let Some((app, id, alarm)) = parts(&system) {
                    let which = response.actionIdentifier();
                    let tap = &*which == unsafe { UNNotificationDefaultActionIdentifier };
                    let dismiss = &*which == unsafe { UNNotificationDismissActionIdentifier };
                    if alarm {
                        fired(&request);
                    } else {
                        let action = if tap { "tap".into() } else if dismiss { "dismiss".into() } else { which.to_string() };
                        let mut payload = json!({ "id": id, "action": action });
                        if let Some(reply) = response.downcast_ref::<UNTextInputNotificationResponse>() {
                            payload["reply"] = json!(reply.userText().to_string());
                        }
                        events::emit(app, "notifications.action", payload);
                    }
                    if let Some(url) = remembered(&request)["url"].as_str().filter(|_| tap) {
                        events::open(app, url);
                    }
                }
                done.call(());
            }
        }
    );

    pub fn start() {
        let Ok(center) = center() else { return };
        let listener: Retained<Listener> = unsafe { msg_send![Listener::alloc(), init] };
        center.setDelegate(Some(ProtocolObject::from_ref(&*listener)));
        // The center does not keep it; it stays for the life of the process.
        std::mem::forget(listener);
        // Alarms that went off while the app was closed.
        let got = RcBlock::new(|all: NonNull<NSArray<UNNotification>>| {
            unsafe { all.as_ref() }.iter().for_each(|n| fired(&n.request()));
        });
        center.getDeliveredNotificationsWithCompletionHandler(&got);
    }

    /// Asks for alert and sound. The system shows its question once; later asks return at once.
    fn authorize(center: &UNUserNotificationCenter) -> Result<(), BridgeError> {
        let (tx, rx) = mpsc::channel::<bool>();
        let asked = RcBlock::new(move |granted: Bool, _err: *mut NSError| {
            let _ = tx.send(granted.as_bool());
        });
        let options = UNAuthorizationOptions::Alert | UNAuthorizationOptions::Sound;
        center.requestAuthorizationWithOptions_completionHandler(options, &asked);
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
        center.getDeliveredNotificationsWithCompletionHandler(&done);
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
        let err = refuse_unsupported_args(&args(r#"{"title": "a", "progress": {}}"#), POST_ARGS).unwrap_err();
        assert_eq!(err.code, "unsupported");
        assert!(err.message.contains("\"progress\""), "{}", err.message);
    }

    #[test]
    fn supported_arguments_pass() {
        assert!(refuse_unsupported_args(&args(r#"{"title": "a", "body": "b", "silent": true}"#), POST_ARGS).is_ok());
        assert!(refuse_unsupported_args(&args(r#"{"id": "x"}"#), ID_ARGS).is_ok());
        assert!(refuse_unsupported_args(&args(r#"{"reply": {}}"#), ID_ARGS).is_err());
    }
}
