//! location.watchBackground on Linux: GeoClue 2 on the system bus. GeoClue starts on demand (it is activated by the bus),
//! and it asks the desktop's location agent before it gives an app any place.
use crate::{events, launchers, modules::Call, types::BridgeError};
use serde_json::{json, Value};
use std::{
    collections::HashMap,
    sync::{atomic::{AtomicBool, Ordering}, Arc, LazyLock, Mutex, MutexGuard},
    thread,
    time::{Duration, Instant},
};
use super::MAX_WATCHES;
use zbus::{
    blocking::{Connection, Proxy},
    zvariant::OwnedObjectPath,
};

const SERVICE: &str = "org.freedesktop.GeoClue2";
const MANAGER: &str = "/org/freedesktop/GeoClue2/Manager";
const MANAGER_IFACE: &str = "org.freedesktop.GeoClue2.Manager";
const CLIENT_IFACE: &str = "org.freedesktop.GeoClue2.Client";
const LOCATION_IFACE: &str = "org.freedesktop.GeoClue2.Location";
/// GeoClue's accuracy levels: 8 is "exact" (GPS or Wi-Fi), the level a fix from a single source gets at most.
const ACCURACY_EXACT: u32 = 8;
/// Every call to the bus gives up after this long, so a stuck service is an error, not a hung worker.
const METHOD_TIMEOUT: Duration = Duration::from_secs(10);
/// How often a watch reads GeoClue's current location. A blocking signal iterator could not be stopped, so the
/// watch reads a property instead, which costs one short call a second.
const POLL: Duration = Duration::from_secs(1);
/// A read of GeoClue that fails this many times in a row ends the watch. One failure is a hiccup, not the end.
const MAX_FAILED_READS: u32 = 5;

/// A watch of one app: its GeoClue client and the flag that ends its thread.
struct Watch {
    app: String,
    client: OwnedObjectPath,
    stop: Arc<AtomicBool>,
}

static WATCHES: LazyLock<Mutex<HashMap<String, Watch>>> = LazyLock::new(Default::default);

fn watches() -> MutexGuard<'static, HashMap<String, Watch>> {
    WATCHES.lock().unwrap_or_else(|e| e.into_inner())
}

/// The system bus, opened once and shared. A failed connect is retried on the next call.
fn system_bus() -> Result<Connection, BridgeError> {
    static BUS: Mutex<Option<Connection>> = Mutex::new(None);
    let mut bus = BUS.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(connection) = bus.as_ref() {
        return Ok(connection.clone());
    }
    let connection = zbus::blocking::connection::Builder::system()
        .and_then(|builder| builder.method_timeout(METHOD_TIMEOUT).build())
        .map_err(|_| BridgeError::new("unavailable", "There is no system bus on this computer"))?;
    *bus = Some(connection.clone());
    Ok(connection)
}

fn unavailable<E>(_: E) -> BridgeError {
    BridgeError::new("unavailable", "GeoClue did not answer: is it installed and running?")
}

/// GeoClue answers the first call only once a location agent runs, so its silence means that there is none.
fn no_client(e: zbus::Error) -> BridgeError {
    match &e {
        zbus::Error::InputOutput(io) if io.kind() == std::io::ErrorKind::TimedOut => BridgeError::new(
            "unavailable",
            "No location agent is running, so GeoClue does not answer. GNOME and KDE run one; on other desktops start \
             one, for example GeoClue's demo agent",
        ),
        _ => unavailable(e),
    }
}

/// A refusal from GeoClue means the desktop's location settings or its agent said no; anything else is a missing or
/// broken service.
fn start_error(e: zbus::Error) -> BridgeError {
    match &e {
        zbus::Error::MethodError(name, _, _) if name.as_str().ends_with("AccessDenied") => refused(),
        _ => unavailable(e),
    }
}

fn refused() -> BridgeError {
    BridgeError::new(
        "os_permission_missing",
        "GeoClue refused this app. Allow it in your desktop's location settings. GeoClue asks through a location agent, \
         which GNOME and KDE run; on other desktops install and start one (for example geoclue's demo agent), or GeoClue \
         refuses every app.",
    )
}

fn check_limit(app: &str) -> Result<(), BridgeError> {
    if watches().values().filter(|w| w.app == app).count() >= MAX_WATCHES {
        return Err(BridgeError::new("in_use", "At most 4 location watches"));
    }
    Ok(())
}

/// Starts GeoClue for the app and keeps reporting fixes on a thread until the watch stops.
pub fn watch(call: &Call, id: &str, every: u64, distance: f64) -> Result<(), BridgeError> {
    start(&call.app.id, id, every, distance)
}

fn start(app_id: &str, id: &str, every: u64, distance: f64) -> Result<(), BridgeError> {
    check_limit(app_id)?;
    let bus = system_bus()?;
    let manager = Proxy::new(&bus, SERVICE, MANAGER, MANAGER_IFACE).map_err(unavailable)?;
    // Not GetClient, which gives every watch of this process the same client: stopping one would end them all.
    let client: OwnedObjectPath = manager.call("CreateClient", &()).map_err(no_client)?;
    let proxy = Proxy::new(&bus, SERVICE, client.as_str(), CLIENT_IFACE).map_err(unavailable)?;
    // GeoClue looks the app up by its desktop entry, which the launcher writes under this name.
    let desktop_id = launchers::desktop_id(app_id);
    proxy.set_property("DesktopId", desktop_id.as_str()).map_err(unavailable)?;
    proxy.set_property("RequestedAccuracyLevel", ACCURACY_EXACT).map_err(unavailable)?;
    proxy.set_property("DistanceThreshold", distance.round() as u32).map_err(unavailable)?;
    let seconds = every.div_ceil(1000).min(u32::MAX as u64) as u32;
    proxy.set_property("TimeThreshold", seconds).map_err(unavailable)?;
    if let Err(e) = proxy.call::<_, _, ()>("Start", &()) {
        let _ = manager.call::<_, _, ()>("DeleteClient", &client);
        return Err(start_error(e));
    }
    drop(proxy);
    let stop = Arc::new(AtomicBool::new(false));
    let watch = Watch { app: app_id.to_string(), client: client.clone(), stop: stop.clone() };
    watches().insert(id.to_string(), watch);
    let (app, id) = (app_id.to_string(), id.to_string());
    thread::spawn(move || report(&bus, &app, &id, &client, Duration::from_millis(every), distance, &stop));
    Ok(())
}

/// Runs one watch until it ends, then frees its slot and its GeoClue client unless stop() already did. The page is not
/// told: the contract has no event for a watch that ends on its own.
fn report(
    bus: &Connection,
    app: &str,
    id: &str,
    client: &OwnedObjectPath,
    every: Duration,
    distance: f64,
    stop: &AtomicBool,
) {
    fixes(bus, app, id, client, every, distance, stop);
    if stop.load(Ordering::SeqCst) {
        return;
    }
    {
        let mut all = watches();
        if all.get(id).is_some_and(|w| &w.client == client) {
            all.remove(id);
        }
    }
    if let Ok(manager) = Proxy::new(bus, SERVICE, MANAGER, MANAGER_IFACE) {
        let _ = manager.call::<_, _, ()>("DeleteClient", client);
    }
}

/// Reports the fixes GeoClue has, no more than one per `every` and only after `distance` metres from the last one.
/// Returns when the watch is stopped or after MAX_FAILED_READS reads in a row fail.
fn fixes(
    bus: &Connection,
    app: &str,
    id: &str,
    client: &OwnedObjectPath,
    every: Duration,
    distance: f64,
    stop: &AtomicBool,
) {
    let Ok(proxy) = Proxy::new(bus, SERVICE, client.as_str(), CLIENT_IFACE) else { return };
    let mut seen: Option<OwnedObjectPath> = None;
    let mut sent: Option<(Instant, Fix)> = None;
    let mut failed = 0;
    loop {
        thread::sleep(POLL);
        if stop.load(Ordering::SeqCst) {
            return;
        }
        // GeoClue drops the client when the watch is gone: the reads then fail for good, and so the watch ends.
        let current = match proxy.get_property::<OwnedObjectPath>("Location") {
            Ok(current) => current,
            Err(_) => {
                failed += 1;
                if failed >= MAX_FAILED_READS {
                    return;
                }
                continue;
            }
        };
        if current.as_str() == "/" || seen.as_ref() == Some(&current) {
            failed = 0;
            continue;
        }
        let Some(fix) = read_fix(bus, current.as_str()) else {
            // The place is read again on the next poll, as it may just have been a late answer.
            failed += 1;
            if failed >= MAX_FAILED_READS {
                return;
            }
            continue;
        };
        failed = 0;
        seen = Some(current);
        if let Some((at, last)) = &sent {
            if at.elapsed() < every || metres(last, &fix) < distance {
                continue;
            }
        }
        events::emit(app, "location.fix", fix_json(id, &fix));
        sent = Some((Instant::now(), fix));
    }
}

/// A fix as GeoClue gives it: unknown values are -1 (or the smallest double for altitude).
#[derive(Clone, Copy, Debug, PartialEq)]
struct Fix {
    lat: f64,
    lng: f64,
    accuracy: f64,
    altitude: f64,
    speed: f64,
    heading: f64,
    time_ms: i64,
}

fn read_fix(bus: &Connection, path: &str) -> Option<Fix> {
    let proxy = Proxy::new(bus, SERVICE, path, LOCATION_IFACE).ok()?;
    let get = |name: &str| proxy.get_property::<f64>(name).ok();
    let (sec, usec): (u64, u64) = proxy.get_property("Timestamp").ok()?;
    Some(Fix {
        lat: get("Latitude")?,
        lng: get("Longitude")?,
        accuracy: get("Accuracy")?,
        altitude: get("Altitude")?,
        speed: get("Speed")?,
        heading: get("Heading")?,
        time_ms: (sec as i64).saturating_mul(1000).saturating_add((usec / 1000) as i64),
    })
}

/// The page's `location.fix` payload, as on macOS.
fn fix_json(id: &str, fix: &Fix) -> Value {
    json!({
        "watchId": id,
        "lat": fix.lat,
        "lng": fix.lng,
        "accuracy": known(fix.accuracy, 0.0),
        "altitude": known(fix.altitude, -1e300),
        "speed": known(fix.speed, 0.0),
        "bearing": known(fix.heading, 0.0),
        "time": fix.time_ms,
        "provider": "geoclue",
    })
}

/// GeoClue's "unknown" values are negative (or the smallest double); a known one is at least `floor`, and zero is a
/// real speed or heading.
fn known(value: f64, floor: f64) -> Option<f64> {
    (value.is_finite() && value >= floor).then_some(value)
}

/// Distance in metres between two fixes (haversine, on a sphere of 6371 km).
fn metres(a: &Fix, b: &Fix) -> f64 {
    let (p1, p2) = (a.lat.to_radians(), b.lat.to_radians());
    let dp = p2 - p1;
    let dl = (b.lng - a.lng).to_radians();
    let h = (dp / 2.0).sin().powi(2) + p1.cos() * p2.cos() * (dl / 2.0).sin().powi(2);
    2.0 * 6_371_000.0 * h.sqrt().min(1.0).asin()
}

/// Stops one watch of the app, or all of them. Returns at once: GeoClue's calls run on a thread of their own.
pub fn stop(app: &str, id: Option<&str>) {
    let gone: Vec<Watch> = {
        let mut all = watches();
        let keys: Vec<String> = all
            .iter()
            .filter(|(key, w)| w.app == app && id.is_none_or(|id| id == key.as_str()))
            .map(|(key, _)| key.clone())
            .collect();
        keys.iter().filter_map(|key| all.remove(key)).collect()
    };
    if gone.is_empty() {
        return;
    }
    thread::spawn(move || {
        let Ok(bus) = system_bus() else { return };
        for watch in gone {
            watch.stop.store(true, Ordering::SeqCst);
            if let Ok(client) = Proxy::new(&bus, SERVICE, watch.client.as_str(), CLIENT_IFACE) {
                let _ = client.call::<_, _, ()>("Stop", &());
            }
            if let Ok(manager) = Proxy::new(&bus, SERVICE, MANAGER, MANAGER_IFACE) {
                let _ = manager.call::<_, _, ()>("DeleteClient", &watch.client);
            }
        }
    });
}

/// GeoClue asks through the desktop's agent when the first watch starts, so there is nothing to ask before. Wi-Fi
/// scans on Linux do not need a place either, so `wifi.scan` only checks its grant.
pub fn allowed(_: &Call) -> Result<(), BridgeError> {
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fix(lat: f64, lng: f64) -> Fix {
        Fix { lat, lng, accuracy: 5.0, altitude: f64::MIN, speed: -1.0, heading: -1.0, time_ms: 0 }
    }

    #[test]
    fn unknown_values_are_null() {
        let v = fix_json("w1", &fix(47.5, 19.0));
        assert_eq!(v["altitude"], Value::Null);
        assert_eq!(v["speed"], Value::Null);
        assert_eq!(v["bearing"], Value::Null);
        assert_eq!(v["accuracy"], json!(5.0));
        assert_eq!(v["provider"], json!("geoclue"));
    }

    #[test]
    fn known_values_pass() {
        let mut f = fix(47.5, 19.0);
        f.altitude = 102.5;
        f.speed = 0.0;
        f.heading = 270.0;
        let v = fix_json("w1", &f);
        assert_eq!(v["altitude"], json!(102.5));
        assert_eq!(v["speed"], json!(0.0));
        assert_eq!(v["bearing"], json!(270.0));
    }

    #[test]
    fn distance_is_about_right() {
        // One degree of latitude is about 111 km.
        let d = metres(&fix(0.0, 0.0), &fix(1.0, 0.0));
        assert!((d - 111_195.0).abs() < 200.0, "{d}");
        assert_eq!(metres(&fix(10.0, 10.0), &fix(10.0, 10.0)), 0.0);
    }

    /// Needs GeoClue on the system bus. Starts a watch and stops it at once; it reports whether GeoClue refused or
    /// started, and whether a fix came within 20 seconds (a fix needs an agent and a location source).
    #[test]
    #[ignore = "needs GeoClue on the system bus"]
    fn live_start_and_stop() {
        let (tx, rx) = std::sync::mpsc::channel::<Value>();
        crate::events::connect(move |_, msg| {
            if let crate::events::Message::Event { name, payload } = msg {
                if name == "location.fix" {
                    let _ = tx.send(payload);
                }
            }
        });
        let app = "live.location.test";
        match start(app, "live-w1", 10_000, 0.0) {
            Ok(()) => println!("GeoClue started the watch"),
            Err(e) => {
                println!("GeoClue refused or is missing: {} ({})", e.code, e.message);
                return;
            }
        }
        let fix = rx.recv_timeout(Duration::from_secs(20)).ok();
        println!("fix came: {}", fix.is_some());
        stop(app, None);
        thread::sleep(Duration::from_millis(1500));
        assert!(watches().values().all(|w| w.app != app));
    }
}
