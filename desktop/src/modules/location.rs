//! location.watchBackground and watchStop, through Core Location, for as long as the app's window is open. Geofences are
//! not here: macOS does not start an app again when the Mac enters a place.
// The helpers below are used by the macOS and Linux code only; elsewhere this module is the unsupported stub.
#![cfg_attr(not(any(target_os = "macos", target_os = "linux")), allow(dead_code))]
use super::{int, invalid, text, Call};
use crate::types::{BridgeError, Outcome};
use serde_json::{json, Value};
use std::sync::atomic::{AtomicU64, Ordering};

const MAX_WATCHES: usize = 4;

pub fn invoke(call: &Call) -> Outcome {
    match call.method {
        "location.watchBackground" => {
            let interval = int(call.args, "intervalMs")?.unwrap_or(0);
            let distance = int(call.args, "minDistanceM")?.unwrap_or(0);
            if !(10_000..=3_600_000).contains(&interval) || !(0..=100_000).contains(&distance) {
                return Err(invalid("intervalMs is 10000 to 3600000 and minDistanceM 0 to 100000"));
            }
            static NEXT: AtomicU64 = AtomicU64::new(1);
            let id = format!("w{}", NEXT.fetch_add(1, Ordering::Relaxed));
            platform::watch(call, &id, interval as u64, distance as f64)?;
            Ok(json!({ "watchId": id }))
        }
        "location.watchStop" => {
            platform::stop(&call.app.id, Some(text(call.args, "watchId")?));
            Ok(Value::Null)
        }
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

/// Whether macOS lets this app see the location; asks if it never did.
pub fn allowed(call: &Call) -> Result<(), BridgeError> {
    platform::allowed(call)
}

pub fn release(app: &str) {
    platform::stop(app, None);
}

#[cfg(not(target_os = "linux"))]
use mac as platform;
#[cfg(target_os = "linux")]
use linux as platform;
#[cfg(target_os = "linux")]
mod linux;

#[cfg(target_os = "macos")]
mod mac {
    use super::*;
    use crate::events;
    use dispatch2::DispatchQueue;
    use objc2::{define_class, msg_send, rc::Retained, runtime::{NSObject, ProtocolObject}, DefinedClass, MainThreadMarker, MainThreadOnly};
    use objc2_core_location::*;
    use objc2_foundation::{NSArray, NSBundle, NSError, NSObjectProtocol};
    use std::{cell::{Cell, RefCell}, collections::HashMap, sync::mpsc, time::{Duration, Instant}};

    pub struct Ivars {
        app: String,
        id: String,
        every: Duration,
        last: Cell<Option<Instant>>,
        /// Told once whether macOS allows it.
        answer: RefCell<Option<mpsc::Sender<bool>>>,
    }

    define_class!(
        #[unsafe(super(NSObject))]
        #[thread_kind = MainThreadOnly]
        #[ivars = Ivars]
        struct Watcher;

        unsafe impl NSObjectProtocol for Watcher {}

        unsafe impl CLLocationManagerDelegate for Watcher {
            #[unsafe(method(locationManagerDidChangeAuthorization:))]
            fn changed(&self, manager: &CLLocationManager) {
                let status = unsafe { manager.authorizationStatus() };
                if status != CLAuthorizationStatus::NotDetermined {
                    if let Some(answer) = self.ivars().answer.take() {
                        let ok = [CLAuthorizationStatus::AuthorizedAlways, CLAuthorizationStatus::AuthorizedWhenInUse];
                        let _ = answer.send(ok.contains(&status));
                    }
                }
            }

            #[unsafe(method(locationManager:didUpdateLocations:))]
            fn updated(&self, _: &CLLocationManager, all: &NSArray<CLLocation>) {
                let w = self.ivars();
                let Some(at) = all.lastObject() else { return };
                if w.last.get().is_some_and(|last| last.elapsed() < w.every) {
                    return;
                }
                w.last.set(Some(Instant::now()));
                events::emit(&w.app, "location.fix", unsafe { fix(&w.id, &at) });
            }

            // Core Location stops for good when it fails and nobody listens.
            #[unsafe(method(locationManager:didFailWithError:))]
            fn failed(&self, _: &CLLocationManager, _: &NSError) {}
        }
    );

    unsafe fn fix(id: &str, at: &CLLocation) -> Value {
        let known = |v: f64| (v >= 0.0).then_some(v);
        let place = at.coordinate();
        json!({
            "watchId": id,
            "lat": place.latitude,
            "lng": place.longitude,
            "accuracy": known(at.horizontalAccuracy()),
            "altitude": known(at.verticalAccuracy()).map(|_| at.altitude()),
            "speed": known(at.speed()),
            "bearing": known(at.course()),
            "time": (at.timestamp().timeIntervalSince1970() * 1000.0) as i64,
            "provider": "network",
        })
    }

    struct Watch {
        app: String,
        manager: Retained<CLLocationManager>,
        _watcher: Retained<Watcher>,
    }

    // Core Location answers on the thread that made the manager, so everything here runs on the main one.
    thread_local!(static WATCHES: RefCell<HashMap<String, Watch>> = RefCell::default());

    fn end(watch: Watch) {
        unsafe {
            watch.manager.stopUpdatingLocation();
            watch.manager.setDelegate(None);
        }
    }

    pub fn allowed(call: &Call) -> Result<(), BridgeError> {
        static NEXT: AtomicU64 = AtomicU64::new(1);
        let id = format!("ask{}", NEXT.fetch_add(1, Ordering::Relaxed));
        let answer = begin(call, "", &id, None);
        stop("", Some(&id));
        answer
    }

    pub fn watch(call: &Call, id: &str, every: u64, distance: f64) -> Result<(), BridgeError> {
        begin(call, &call.app.id, id, Some((every, distance)))
    }

    /// Without `every` and `distance` it only asks for the permission.
    fn begin(call: &Call, app: &str, id: &str, how: Option<(u64, f64)>) -> Result<(), BridgeError> {
        let (every, distance) = how.unwrap_or_default();
        if NSBundle::mainBundle().bundleIdentifier().is_none() {
            return Err(BridgeError::new("unavailable", "Location needs the Barebone app bundle"));
        }
        let (answer, allowed) = mpsc::channel();
        let (full, is_full) = mpsc::channel();
        let ivars = Ivars {
            app: app.into(),
            id: id.into(),
            every: Duration::from_millis(every),
            last: Cell::new(None),
            answer: RefCell::new(Some(answer)),
        };
        call.ui.on_main(Box::new(move || {
            let Some(mtm) = MainThreadMarker::new() else { return };
            WATCHES.with_borrow_mut(|watches| {
                let app = ivars.app.clone();
                let id = ivars.id.clone();
                let too_many = watches.values().filter(|w| w.app == app).count() >= MAX_WATCHES;
                let _ = full.send(too_many);
                if too_many {
                    return;
                }
                let this = mtm.alloc::<Watcher>().set_ivars(ivars);
                let watcher: Retained<Watcher> = unsafe { msg_send![super(this), init] };
                let manager = unsafe {
                    let manager = CLLocationManager::new();
                    manager.setDelegate(Some(ProtocolObject::from_ref(&*watcher)));
                    if distance > 0.0 {
                        manager.setDistanceFilter(distance);
                    }
                    // Asks if macOS never did.
                    manager.requestWhenInUseAuthorization();
                    if how.is_some() {
                        manager.startUpdatingLocation();
                    }
                    manager
                };
                watches.insert(id, Watch { app, manager, _watcher: watcher });
            });
        }));
        if is_full.recv().unwrap_or(true) {
            return Err(BridgeError::new("in_use", "At most 4 location watches"));
        }
        if allowed.recv_timeout(Duration::from_secs(120)) == Ok(true) {
            return Ok(());
        }
        stop(app, Some(id));
        Err(BridgeError::new(
            "os_permission_missing",
            "Allow this app in System Settings, Privacy & Security, Location Services",
        ))
    }

    /// One watch of an app, or all of them. Also called on the main thread, so it does not wait.
    pub fn stop(app: &str, id: Option<&str>) {
        let (app, id) = (app.to_string(), id.map(str::to_string));
        DispatchQueue::main().exec_async(move || {
            WATCHES.with_borrow_mut(|watches| {
                let these = watches.iter().filter(|(k, w)| w.app == app && id.as_ref().is_none_or(|id| id == *k));
                let these: Vec<String> = these.map(|(k, _)| k.clone()).collect();
                these.iter().filter_map(|k| watches.remove(k)).for_each(end);
            });
        });
    }
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
mod mac {
    use super::*;

    pub fn watch(_: &Call, _: &str, _: u64, _: f64) -> Result<(), BridgeError> {
        Err(BridgeError::new("unsupported", "Location is not available on this platform yet"))
    }
    pub fn allowed(_: &Call) -> Result<(), BridgeError> {
        Err(BridgeError::new("unsupported", "Location is not available on this platform yet"))
    }
    pub fn stop(_: &str, _: Option<&str>) {}
}
