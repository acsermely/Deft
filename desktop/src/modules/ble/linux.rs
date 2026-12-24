//! ble.* on Linux, through BlueZ (org.bluez) on the system bus. A device is named by its address, as on Android.
//!
//! BlueZ keeps the devices and the GATT tree of the adapter in one object tree. This module keeps a copy of that tree
//! and updates it from BlueZ's signals, so that calls and scan results come from memory. Nothing holds the state lock
//! across a D-Bus call, because the signal handler needs it while a call waits for its answer.
use super::{bits, uuid, Filter, Seen, PERMISSIONS, PROPERTIES};
use crate::modules::{bytes, int, invalid, text, wire, Call};
use crate::{events, types::{BridgeError, Outcome}};
use serde::{de::DeserializeOwned, Serialize};
use serde_json::{json, Map, Value};
use std::{
    collections::{BTreeMap, HashMap},
    future::Future,
    pin::Pin,
    sync::{mpsc::{self, RecvTimeoutError}, Arc, LazyLock, Mutex, MutexGuard, Weak},
    task::{Context, Poll, Waker},
    thread,
    time::{Duration, Instant},
};
use zbus::{
    blocking::{fdo::DBusProxy, Connection, MessageIterator, Proxy},
    fdo::ObjectManager,
    interface,
    message::Message,
    names::BusName,
    zvariant::{DynamicType, ObjectPath, OwnedObjectPath, OwnedValue, Type, Value as Variant},
    MatchRule,
};

const BLUEZ: &str = "org.bluez";
const ADAPTER: &str = "org.bluez.Adapter1";
const DEVICE: &str = "org.bluez.Device1";
const GATT_SERVICE: &str = "org.bluez.GattService1";
const GATT_CHARACTERISTIC: &str = "org.bluez.GattCharacteristic1";
const GATT_DESCRIPTOR: &str = "org.bluez.GattDescriptor1";
const GATT_MANAGER: &str = "org.bluez.GattManager1";
const ADVERTISING_MANAGER: &str = "org.bluez.LEAdvertisingManager1";
/// Where this process exports its GATT services; BlueZ asks the object manager at this path.
const ROOT: &str = "/app/barebone/ble";
const ADVERTISEMENT: &str = "/app/barebone/advertisement";
/// Device properties that come from advertisements. A change of one of them during a scan means the device was seen.
const SEEN_KEYS: [&str; 7] = ["RSSI", "ManufacturerData", "ServiceData", "UUIDs", "Name", "TxPower", "Connectable"];
/// Every call to BlueZ gives up after this long. A connection may take nearly as long.
const METHOD_TIMEOUT: Duration = Duration::from_secs(25);
const CONNECT_WAIT: Duration = Duration::from_secs(20);
/// How long a page gets to answer a write that asks for a response, as on macOS.
const ANSWER_WAIT: Duration = Duration::from_secs(10);
/// Writes that wait for an answer at once; the rest are refused, so a page that stops answering cannot pile them up.
const MAX_PENDING: usize = 64;
/// A share of MAX_PENDING for each remote device, so that one device cannot take every slot.
const MAX_PENDING_PER_DEVICE: usize = 8;
/// The page gets at most one scan result per device in this interval (five a second), as Android's own limit.
const SCAN_INTERVAL: Duration = Duration::from_millis(200);
/// A device not seen for this long loses its record, so a scan of random addresses stays bounded.
const SCAN_RECORD_AGE: Duration = Duration::from_secs(10);

type Props = HashMap<String, OwnedValue>;
/// Object path -> interface -> property.
type Objects = HashMap<String, HashMap<String, Props>>;
/// Events to send once the state lock is free: app, event, payload.
type Out = Vec<(String, &'static str, Value)>;

/// Something this process exported for BlueZ, so that it can be taken away again.
#[derive(Clone, Copy)]
enum Kind {
    Service,
    Characteristic,
    Descriptor,
    Manager,
    Advertisement,
}

struct Scan {
    /// Tells the flusher thread of this scan apart from the ones before and after it.
    id: u64,
    app: String,
    filters: Vec<Filter>,
    adapter: String,
    /// The last result sent per device, and the newest one held back for the flusher.
    sent: HashMap<String, Throttle>,
}

/// What the page last heard about one device during a scan.
struct Throttle {
    at: Instant,
    held: Option<Value>,
}

/// A device an app connected. `ours` is false when the device was connected before, by someone else: it is left
/// connected when the app lets go of it.
struct Link {
    app: String,
    ours: bool,
}

#[derive(Clone)]
struct Descriptor {
    uuid: String,
    value: Arc<Mutex<Vec<u8>>>,
}

/// Descriptors the page adds can be read and written by the central; BlueZ needs the flags to say so.
const DESCRIPTOR_FLAGS: [&str; 1] = ["read"];

#[derive(Clone)]
struct Chr {
    uuid: String,
    flags: Vec<String>,
    value: Arc<Mutex<Vec<u8>>>,
    descriptors: Vec<Descriptor>,
    /// The object path it was exported at; empty until the services are registered.
    path: String,
}

#[derive(Clone)]
struct Service {
    primary: bool,
    characteristics: Vec<Chr>,
}

#[derive(Default)]
struct Bluez {
    /// The unique name of BlueZ on the bus, while it runs. Signals from anyone else are ignored.
    owner: Option<String>,
    objects: Objects,
    /// Whether the last state we announced was enabled.
    announced: bool,
    scan: Option<Scan>,
    links: HashMap<String, Link>,
    /// The app that exports services and advertises: one at a time.
    host: Option<String>,
    advertising: bool,
    /// The services of the host app, by uuid.
    services: BTreeMap<String, Service>,
    exported: Vec<(String, Kind)>,
    /// The adapter the services are registered on with BlueZ. BlueZ keeps a registration across a power cycle, so it
    /// is taken back before the next one, and when the adapter goes off.
    registered_at: Option<String>,
    /// The adapter the advertisement is registered on with BlueZ, for the same reason.
    advertised_at: Option<String>,
    /// Exported objects that BlueZ no longer knows about. The listener takes them away after its lock is free.
    stale: Vec<(String, Kind)>,
    /// Registrations to take back from BlueZ: adapter, manager interface, method and the object's path.
    unbind: Vec<(String, &'static str, &'static str, &'static str)>,
    /// Answers to writes that wait for the page, by request id.
    pending: HashMap<String, Arc<Waiter>>,
    requests: u64,
    scans: u64,
}

static STATE: LazyLock<Mutex<Bluez>> = LazyLock::new(Default::default);
static BUS: Mutex<Option<Connection>> = Mutex::new(None);
/// Serializes changes to the exported services. The state lock is not held over BlueZ calls, so without this two
/// changes could each start from the same list and one would be lost.
static CHANGE: Mutex<()> = Mutex::new(());

fn state() -> MutexGuard<'static, Bluez> {
    STATE.lock().unwrap_or_else(|e| e.into_inner())
}

fn change() -> MutexGuard<'static, ()> {
    CHANGE.lock().unwrap_or_else(|e| e.into_inner())
}

fn held(value: &Mutex<Vec<u8>>) -> MutexGuard<'_, Vec<u8>> {
    value.lock().unwrap_or_else(|e| e.into_inner())
}

pub fn ask_system() -> Result<(), BridgeError> {
    Ok(())
}

// ---- the bus and BlueZ's tree ----

/// The system bus, opened once. The first use starts the signal listener and reads BlueZ's tree; a later use reads it
/// again when BlueZ was not running before.
fn bus() -> Result<Connection, BridgeError> {
    let mut slot = BUS.lock().unwrap_or_else(|e| e.into_inner());
    if slot.is_none() {
        let connection = zbus::blocking::connection::Builder::system()
            .and_then(|builder| builder.method_timeout(METHOD_TIMEOUT).build())
            .map_err(|_| BridgeError::new("unavailable", "There is no system bus, so there is no Bluetooth service"))?;
        listen(&connection)?;
        *slot = Some(connection);
    }
    let bus = slot.clone().ok_or_else(|| BridgeError::new("unavailable", "There is no system bus"))?;
    drop(slot);
    if state().owner.is_none() {
        refresh(&bus)?;
    }
    Ok(bus)
}

/// Asks for BlueZ's signals and starts the thread that reads them. The rules are added before the tree is read, so no
/// change is missed in between.
fn listen(bus: &Connection) -> Result<(), BridgeError> {
    let dbus = DBusProxy::new(bus).map_err(failure)?;
    // The name is checked in on_message: zbus cannot parse a rule with an argument match here.
    let rules = [
        "type='signal',sender='org.bluez'",
        "type='signal',sender='org.freedesktop.DBus',interface='org.freedesktop.DBus',member='NameOwnerChanged'",
    ];
    for rule in rules {
        let rule = MatchRule::try_from(rule).map_err(|e| failed(e.to_string()))?;
        dbus.add_match_rule(rule).map_err(|e| failed(e.to_string()))?;
    }
    let messages = MessageIterator::from(bus);
    let bus = bus.clone();
    thread::spawn(move || {
        for message in messages.flatten() {
            on_message(&bus, &message);
        }
    });
    Ok(())
}

/// Reads BlueZ's whole tree and its unique name. A BlueZ that is not running is started by this call.
fn refresh(bus: &Connection) -> Result<(), BridgeError> {
    let managed: HashMap<OwnedObjectPath, HashMap<String, Props>> = bluez(
        bus, "/", "org.freedesktop.DBus.ObjectManager", "GetManagedObjects", &(),
    )
    .map_err(|_| BridgeError::new("unavailable", "BlueZ, the Bluetooth service, is not running"))?;
    let dbus = DBusProxy::new(bus).map_err(failure)?;
    let owner = dbus.get_name_owner(BusName::from_static_str(BLUEZ).map_err(|e| failed(e.to_string()))?);
    let owner = owner.map_err(|_| BridgeError::new("unavailable", "BlueZ, the Bluetooth service, is not running"))?;
    let mut out = Out::new();
    {
        let mut s = state();
        s.owner = Some(owner.to_string());
        s.objects = managed.into_iter().map(|(path, ifaces)| (path.to_string(), ifaces)).collect();
        settle(&mut s, &mut out);
    }
    send(out);
    take_stale(bus);
    Ok(())
}

/// Takes in one signal. Runs on the listener thread.
fn on_message(bus: &Connection, message: &Message) {
    let header = message.header();
    let (Some(iface), Some(member)) = (header.interface(), header.member()) else { return };
    let (iface, member) = (iface.as_str(), member.as_str());
    let from_bus = header.sender().is_some_and(|s| s.as_str() == "org.freedesktop.DBus");
    if iface == "org.freedesktop.DBus" && member == "NameOwnerChanged" {
        // Only the bus daemon may say who owns a name; a program can send a signal with this name too.
        if from_bus {
            if let Ok((name, _, new)) = message.body().deserialize::<(String, String, String)>() {
                if name == BLUEZ && new.is_empty() {
                    let mut out = Out::new();
                    {
                        let mut s = state();
                        s.owner = None;
                        s.objects.clear();
                        settle(&mut s, &mut out);
                    }
                    send(out);
                    take_stale(bus);
                } else if name == BLUEZ {
                    let _ = refresh(bus);
                }
            }
        }
        return;
    }
    // Only the current owner of the name is trusted; a program that takes the name later is not.
    let owner = state().owner.clone();
    let from = header.sender().map(|s| s.as_str().to_string());
    if owner.is_none() || from != owner {
        return;
    }
    let Some(path) = header.path().map(|p| p.to_string()) else { return };
    let mut out = Out::new();
    match (iface, member) {
        ("org.freedesktop.DBus.ObjectManager", "InterfacesAdded") => {
            let Ok((added, ifaces)) = message.body().deserialize::<(OwnedObjectPath, HashMap<String, Props>)>() else {
                return;
            };
            let mut s = state();
            let added = added.to_string();
            let is_device = ifaces.contains_key(DEVICE);
            if is_device {
                let address = address_of(&added).unwrap_or_default();
                if let Some(scan) = s.scan.as_mut() {
                    scan_result(scan, &address, &ifaces[DEVICE], Instant::now(), &mut out);
                }
            }
            let is_adapter = ifaces.contains_key(ADAPTER);
            let entry = s.objects.entry(added).or_default();
            entry.extend(ifaces);
            if is_adapter {
                settle(&mut s, &mut out);
            }
        }
        ("org.freedesktop.DBus.ObjectManager", "InterfacesRemoved") => {
            let Ok((gone, ifaces)) = message.body().deserialize::<(OwnedObjectPath, Vec<String>)>() else { return };
            let mut s = state();
            let gone = gone.to_string();
            if ifaces.iter().any(|i| i == DEVICE) {
                if let Some(link) = s.links.remove(&gone) {
                    let payload = json!({ "deviceId": address_of(&gone), "connected": false, "status": 0 });
                    out.push((link.app, "ble.connection", payload));
                }
            }
            let now_empty = s.objects.get_mut(&gone).is_some_and(|entry| {
                entry.retain(|iface, _| !ifaces.contains(iface));
                entry.is_empty()
            });
            if now_empty {
                s.objects.remove(&gone);
            }
            if ifaces.iter().any(|i| i == ADAPTER) {
                settle(&mut s, &mut out);
            }
        }
        ("org.freedesktop.DBus.Properties", "PropertiesChanged") => {
            let Ok((changed_iface, changed, gone)) =
                message.body().deserialize::<(String, Props, Vec<String>)>()
            else {
                return;
            };
            let mut s = state();
            properties_changed(&mut s, &path, &changed_iface, changed, gone, &mut out);
        }
        _ => {}
    }
    send(out);
    take_stale(bus);
}

fn properties_changed(s: &mut Bluez, path: &str, iface: &str, changed: Props, gone: Vec<String>, out: &mut Out) {
    let keys: Vec<String> = changed.keys().cloned().collect();
    let entry = s.objects.entry(path.to_string()).or_default().entry(iface.to_string()).or_default();
    entry.extend(changed);
    for key in gone {
        entry.remove(&key);
    }
    match iface {
        DEVICE => {
            let connected = s.objects.get(path).and_then(|i| i.get(DEVICE)).and_then(|p| prop::<bool>(p, "Connected"));
            if keys.iter().any(|k| k == "Connected") {
                if connected == Some(true) {
                    if let Some(link) = s.links.get(path) {
                        out.push((link.app.clone(), "ble.connection", connection_json(path, true)));
                    }
                } else if let Some(link) = s.links.remove(path) {
                    out.push((link.app, "ble.connection", connection_json(path, false)));
                }
            }
            if keys.iter().any(|k| SEEN_KEYS.contains(&k.as_str())) {
                if let Some(scan) = s.scan.as_mut() {
                    let props = &s.objects[path][DEVICE];
                    scan_result(scan, &address_of(path).unwrap_or_default(), props, Instant::now(), out);
                }
            }
        }
        ADAPTER if keys.iter().any(|k| k == "Powered") => settle(s, out),
        GATT_CHARACTERISTIC if keys.iter().any(|k| k == "Value") => {
            let Some(device) = device_of(path) else { return };
            let Some(link) = s.links.get(device) else { return };
            let props = &s.objects[path][GATT_CHARACTERISTIC];
            if !prop::<bool>(props, "Notifying").unwrap_or(false) {
                return;
            }
            let service = prop::<OwnedObjectPath>(props, "Service").map(|p| p.to_string()).unwrap_or_default();
            let payload = json!({
                "deviceId": address_of(path),
                "service": service_uuid(s, &service),
                "characteristic": prop::<String>(props, "UUID").unwrap_or_default(),
                "data": wire(&prop::<Vec<u8>>(props, "Value").unwrap_or_default()),
            });
            out.push((link.app.clone(), "ble.characteristic", payload));
        }
        _ => {}
    }
}

/// Brings the announced state, the adapter's power, in line with what BlueZ now has. When the adapter is off or gone,
/// what was running is ended and its apps are told. What this process exported stays on our object server until it
/// is taken away, and an export that is still there makes the next one fail; so it goes to `stale`, which the caller
/// empties with take_stale once its lock is free.
fn settle(s: &mut Bluez, out: &mut Out) {
    let enabled = adapter_of(&s.objects).is_some_and(|(_, powered)| powered) && s.owner.is_some();
    if enabled == s.announced {
        return;
    }
    let apps = involved(s);
    if !enabled {
        for (device, link) in s.links.drain() {
            out.push((link.app, "ble.connection", connection_json(&device, false)));
        }
        s.scan = None;
        s.host = None;
        s.advertising = false;
        s.services.clear();
        s.stale.append(&mut s.exported);
        s.stale.push((ADVERTISEMENT.into(), Kind::Advertisement));
        if let Some(adapter) = s.registered_at.take() {
            s.unbind.push((adapter, GATT_MANAGER, "UnregisterApplication", ROOT));
        }
        if let Some(adapter) = s.advertised_at.take() {
            s.unbind.push((adapter, ADVERTISING_MANAGER, "UnregisterAdvertisement", ADVERTISEMENT));
        }
        for waiter in std::mem::take(&mut s.pending).into_values() {
            waiter.finish(None);
        }
    }
    s.announced = enabled;
    out.extend(apps.into_iter().map(|app| (app, "ble.adapter", json!({ "enabled": enabled }))));
}

/// Takes away the objects settle left behind. Called by the listener after it has sent its events and let go of the
/// state lock, because removing an object waits for the object server, which may be busy with a BlueZ request.
fn take_stale(bus: &Connection) {
    let (stale, unbind) = {
        let mut s = state();
        (std::mem::take(&mut s.stale), std::mem::take(&mut s.unbind))
    };
    // BlueZ may have forgotten these already, when the adapter went; then the call fails and nothing is lost.
    for (adapter, iface, method, path) in unbind {
        if let Ok(path) = ObjectPath::from_static_str(path) {
            let _ = bluez::<()>(bus, &adapter, iface, method, &(path,));
        }
    }
    if !stale.is_empty() {
        unexport(bus, stale);
    }
}

/// The apps that hold something from this module: a scan, a link or the peripheral role.
fn involved(s: &Bluez) -> Vec<String> {
    let mut apps: Vec<String> = s.scan.iter().map(|scan| scan.app.clone()).collect();
    apps.extend(s.host.clone());
    apps.extend(s.links.values().map(|link| link.app.clone()));
    apps.sort();
    apps.dedup();
    apps
}

/// Passes one advertisement of a device on to the page, when a filter of the scan takes it. The first one for a device
/// goes at once; one that comes within SCAN_INTERVAL of the last is held, and the newest held one goes out with the
/// flusher. A device is never dropped, only slowed down.
fn scan_result(scan: &mut Scan, address: &str, props: &Props, now: Instant, out: &mut Out) {
    let (seen, payload) = advertisement(address, props);
    if !scan.filters.is_empty() && !scan.filters.iter().any(|f| f.fits(&seen)) {
        return;
    }
    match scan.sent.get_mut(address) {
        Some(throttle) if now.duration_since(throttle.at) < SCAN_INTERVAL => throttle.held = Some(payload),
        Some(throttle) => {
            throttle.at = now;
            throttle.held = None;
            out.push((scan.app.clone(), "ble.scanResult", payload));
        }
        None => {
            scan.sent.insert(address.to_string(), Throttle { at: now, held: None });
            out.push((scan.app.clone(), "ble.scanResult", payload));
        }
    }
}

impl Scan {
    /// Sends the held result of each device that the interval allows, and forgets devices not seen for SCAN_RECORD_AGE.
    fn flush(&mut self, now: Instant, out: &mut Out) {
        let app = self.app.clone();
        self.sent.retain(|_, throttle| {
            if now.duration_since(throttle.at) >= SCAN_INTERVAL {
                if let Some(payload) = throttle.held.take() {
                    throttle.at = now;
                    out.push((app.clone(), "ble.scanResult", payload));
                }
            }
            now.duration_since(throttle.at) < SCAN_RECORD_AGE
        });
    }
}

/// Sends the held scan results every SCAN_INTERVAL while scan `id` runs. One thread per scan; it ends with the scan.
fn flush_scan(id: u64) {
    loop {
        thread::sleep(SCAN_INTERVAL);
        let mut out = Out::new();
        {
            let mut s = state();
            match s.scan.as_mut() {
                Some(scan) if scan.id == id => scan.flush(Instant::now(), &mut out),
                _ => return,
            }
        }
        send(out);
    }
}

fn send(out: Out) {
    for (app, event, payload) in out {
        events::emit(&app, event, payload);
    }
}

fn connection_json(device: &str, connected: bool) -> Value {
    // BlueZ does not say why a link ended, so the status is always 0.
    json!({ "deviceId": address_of(device), "connected": connected, "status": 0 })
}

// ---- reading BlueZ's tree ----

fn prop<T: TryFrom<OwnedValue>>(props: &Props, key: &str) -> Option<T> {
    props.get(key).cloned().and_then(|v| T::try_from(v).ok())
}

/// The first adapter that is powered, else the first one; with whether it is powered.
fn adapter_of(objects: &Objects) -> Option<(String, bool)> {
    let mut adapters: Vec<(&String, bool)> = objects
        .iter()
        .filter_map(|(path, ifaces)| Some((path, prop::<bool>(ifaces.get(ADAPTER)?, "Powered").unwrap_or(false))))
        .collect();
    adapters.sort();
    let chosen = adapters.iter().find(|(_, on)| *on).or(adapters.first())?;
    Some((chosen.0.clone(), chosen.1))
}

/// The address of a device object: BlueZ names it dev_AA_BB_CC_DD_EE_FF.
fn address_of(path: &str) -> Option<String> {
    let name = path.rsplit('/').next()?.strip_prefix("dev_")?;
    let address = name.replace('_', ":");
    Some(address.to_ascii_uppercase())
}

/// The device object that holds a path (a service, characteristic or descriptor).
fn device_of(path: &str) -> Option<&str> {
    let start = path.find("/dev_")?;
    let rest = &path[start + 1..];
    Some(match rest.find('/') {
        Some(end) => &path[..start + 1 + end],
        None => path,
    })
}

/// Whether `path` is `parent` or lies under it.
fn under(path: &str, parent: &str) -> bool {
    path.strip_prefix(parent).is_some_and(|rest| rest.is_empty() || rest.starts_with('/'))
}

/// The object path of a device, found from its address; None when BlueZ does not know it.
fn device_path(objects: &Objects, address: &str) -> Option<String> {
    let suffix = format!("/dev_{}", address.replace(':', "_"));
    objects.iter().find(|(path, ifaces)| path.ends_with(&suffix) && ifaces.contains_key(DEVICE)).map(|(p, _)| p.clone())
}

fn service_uuid(s: &Bluez, service_path: &str) -> String {
    s.objects
        .get(service_path)
        .and_then(|ifaces| ifaces.get(GATT_SERVICE))
        .and_then(|props| prop::<String>(props, "UUID"))
        .unwrap_or_default()
}

/// The properties a BlueZ characteristic flag gives, in the Bluetooth bits of the contract.
fn property_bits(flags: &[String]) -> usize {
    flags.iter().fold(0, |all, flag| {
        all | match flag.as_str() {
            "broadcast" => 0x01,
            "read" => 0x02,
            "write-without-response" => 0x04,
            "write" => 0x08,
            "notify" => 0x10,
            "indicate" => 0x20,
            "authenticated-signed-writes" => 0x40,
            "extended-properties" => 0x80,
            _ => 0,
        }
    })
}

/// The payload of a scan result, and what the filters see.
fn advertisement(address: &str, props: &Props) -> (Seen, Value) {
    let name: String = prop(props, "Name").unwrap_or_default();
    let services: Vec<String> = prop::<Vec<String>>(props, "UUIDs")
        .unwrap_or_default()
        .iter()
        .filter_map(|u| uuid(u).ok())
        .collect();
    let mut service_data = Map::new();
    for (id, value) in prop::<HashMap<String, OwnedValue>>(props, "ServiceData").unwrap_or_default() {
        if let (Ok(id), Ok(data)) = (uuid(&id), Vec::<u8>::try_from(value)) {
            service_data.insert(id, wire(&data));
        }
    }
    // The first maker in number order is the one filters look at, as on macOS.
    let mut makers = BTreeMap::new();
    for (id, value) in prop::<HashMap<u16, OwnedValue>>(props, "ManufacturerData").unwrap_or_default() {
        if let Ok(data) = Vec::<u8>::try_from(value) {
            makers.insert(id, data);
        }
    }
    let maker = makers.iter().next().map(|(id, data)| (i64::from(*id), data.clone()));
    let made: Map<String, Value> = makers.iter().map(|(id, data)| (id.to_string(), wire(data))).collect();
    let mut payload = json!({
        "deviceId": address,
        "address": address,
        "name": name,
        "isConnectable": prop::<bool>(props, "Connectable").unwrap_or(false),
        "serviceUuids": services,
        "serviceData": service_data,
        "manufacturerData": made,
    });
    if let Some(rssi) = prop::<i16>(props, "RSSI") {
        payload["rssi"] = json!(rssi);
    }
    if let Some(power) = prop::<i16>(props, "TxPower") {
        payload["txPower"] = json!(power);
    }
    let seen = Seen { id: address.into(), name, services, maker };
    (seen, payload)
}

/// The services of a device, with their characteristics and descriptors, as ble.services gives them.
fn services_json(objects: &Objects, device: &str) -> Vec<Value> {
    let mut paths: Vec<&String> = objects.keys().filter(|p| under(p, device)).collect();
    paths.sort();
    let mut out = Vec::new();
    for path in &paths {
        let Some(service) = objects[*path].get(GATT_SERVICE) else { continue };
        let mut characteristics = Vec::new();
        let mut number = 0u64;
        for cpath in &paths {
            let Some(c) = objects[*cpath].get(GATT_CHARACTERISTIC) else { continue };
            if prop::<OwnedObjectPath>(c, "Service").map(|p| p.to_string()).as_deref() != Some(path.as_str()) {
                continue;
            }
            number += 1;
            let flags: Vec<String> = prop(c, "Flags").unwrap_or_default();
            let descriptors: Vec<String> = paths
                .iter()
                .filter_map(|dpath| objects[*dpath].get(GATT_DESCRIPTOR).map(|d| (dpath, d)))
                .filter(|(_, d)| {
                    let owner = prop::<OwnedObjectPath>(d, "Characteristic");
                    owner.map(|p| p.to_string()).as_deref() == Some(cpath.as_str())
                })
                .filter_map(|(_, d)| prop::<String>(d, "UUID"))
                .collect();
            characteristics.push(json!({
                "uuid": prop::<String>(c, "UUID").unwrap_or_default(),
                "instanceId": prop::<u16>(c, "Handle").map_or(number, u64::from),
                "properties": property_bits(&flags),
                "permissions": 0,
                "descriptors": descriptors,
            }));
        }
        out.push(json!({
            "uuid": prop::<String>(service, "UUID").unwrap_or_default(),
            "type": if prop::<bool>(service, "Primary").unwrap_or(true) { "primary" } else { "secondary" },
            "included": [],
            "characteristics": characteristics,
        }));
    }
    out
}

/// The path of a characteristic of a device, by the UUIDs a call names.
fn characteristic_path(
    objects: &Objects,
    device: &str,
    service: &str,
    characteristic: &str,
) -> Result<String, BridgeError> {
    let service_path = objects
        .iter()
        .find(|(path, ifaces)| {
            under(path, device)
                && ifaces.get(GATT_SERVICE).and_then(|p| prop::<String>(p, "UUID")).as_deref() == Some(service)
        })
        .map(|(path, _)| path.clone())
        .ok_or_else(|| unknown("service"))?;
    objects
        .iter()
        .find(|(_, ifaces)| {
            ifaces.get(GATT_CHARACTERISTIC).is_some_and(|c| {
                prop::<OwnedObjectPath>(c, "Service").map(|p| p.to_string()).as_deref() == Some(service_path.as_str())
                    && prop::<String>(c, "UUID").as_deref() == Some(characteristic)
            })
        })
        .map(|(path, _)| path.clone())
        .ok_or_else(|| unknown("characteristic"))
}

fn descriptor_path(objects: &Objects, characteristic_path: &str, descriptor: &str) -> Result<String, BridgeError> {
    objects
        .iter()
        .find(|(_, ifaces)| {
            ifaces.get(GATT_DESCRIPTOR).is_some_and(|d| {
                let owner = prop::<OwnedObjectPath>(d, "Characteristic");
                owner.map(|p| p.to_string()).as_deref() == Some(characteristic_path)
                    && prop::<String>(d, "UUID").as_deref() == Some(descriptor)
            })
        })
        .map(|(path, _)| path.clone())
        .ok_or_else(|| unknown("descriptor"))
}

// ---- BlueZ calls and their errors ----

fn bluez<R: DeserializeOwned + Type>(
    bus: &Connection,
    path: &str,
    iface: &str,
    method: &str,
    body: &(impl Serialize + DynamicType),
) -> Result<R, BridgeError> {
    let proxy = Proxy::new(bus, BLUEZ, path, iface).map_err(failure)?;
    proxy.call(method, body).map_err(failure)
}

/// BlueZ's answer as a bridge error. Errors that come from the device's security are named as such.
fn failure(e: zbus::Error) -> BridgeError {
    match &e {
        zbus::Error::MethodError(name, text, _) => {
            let name = name.as_str();
            let detail = text.clone().unwrap_or_default();
            if name.ends_with("ServiceUnknown") || name.ends_with("NameHasNoOwner") {
                return BridgeError::new("unavailable", "BlueZ, the Bluetooth service, is not running");
            }
            let secured = name.ends_with("NotPermitted") || name.ends_with("NotAuthorized")
                || detail.contains("ncrypt") || detail.contains("uthentic") || detail.contains("nsufficient");
            if secured {
                return failed(format!(
                    "The device needs pairing or encryption, which Barebone does not start: {detail}"
                ));
            }
            let short = name.rsplit('.').next().unwrap_or(name);
            failed(if detail.is_empty() { format!("BlueZ: {short}") } else { format!("BlueZ: {detail}") })
        }
        zbus::Error::InputOutput(io) if io.kind() == std::io::ErrorKind::TimedOut => {
            failed("the device did not answer in time")
        }
        _ => failed(e.to_string()),
    }
}

fn failed(message: impl Into<String>) -> BridgeError {
    BridgeError::new("failed", message)
}

fn unknown(what: &str) -> BridgeError {
    failed(format!("no such {what}: discover the device first"))
}

/// The address a call names: 17 characters, six hex pairs with colons.
fn address(call: &Call) -> Result<String, BridgeError> {
    let raw = text(call.args, "deviceId")?.to_ascii_uppercase();
    let good = raw.len() == 17
        && raw.bytes().enumerate().all(|(i, b)| if i % 3 == 2 { b == b':' } else { b.is_ascii_hexdigit() });
    good.then_some(raw).ok_or_else(|| invalid("deviceId must be an address that ble.scanResult gave"))
}

/// A device and the app's link to it. A device another app holds is in use; one nobody holds is not connected.
fn linked(s: &Bluez, app: &str, device: &str) -> Result<(), BridgeError> {
    match s.links.get(device) {
        Some(link) if link.app == app => Ok(()),
        Some(_) => Err(BridgeError::new("in_use", "Another app is connected to this device")),
        None => Err(failed("not connected")),
    }
}

// ---- the bridge ----

pub fn invoke(call: &Call) -> Outcome {
    let app = call.app.id.as_str();
    if call.method == "ble.state" {
        return state_of(app);
    }
    let bus = bus()?;
    let (adapter, powered) = adapter_of(&state().objects)
        .ok_or_else(|| BridgeError::new("unavailable", "This computer has no Bluetooth adapter"))?;
    if !powered {
        return Err(BridgeError::new("unavailable", "Bluetooth is off"));
    }
    match call.method {
        "ble.scanStart" => scan(app, call, &bus, &adapter),
        "ble.scanStop" => {
            stop_scan(&bus, app);
            Ok(Value::Null)
        }
        "ble.connect" => {
            if call.args.get("autoConnect") == Some(&json!(true)) {
                return Err(BridgeError::new(
                    "unsupported",
                    "BlueZ connects only while the app asks, not in the background",
                ));
            }
            connect(app, &bus, &address(call)?)
        }
        "ble.disconnect" => disconnect(app, &bus, &address(call)?),
        "ble.discover" => discover(app, &address(call)?),
        "ble.services" => {
            let device = address(call)?;
            let s = state();
            let path = device_path(&s.objects, &device).ok_or_else(|| failed("not connected"))?;
            linked(&s, app, &path)?;
            Ok(json!({ "services": services_json(&s.objects, &path) }))
        }
        "ble.read" => {
            let (path, bus) = locate(app, call)?;
            let data: Vec<u8> =
                bluez(&bus, &path, GATT_CHARACTERISTIC, "ReadValue", &(HashMap::<String, Variant>::new()))?;
            Ok(json!({ "data": wire(&data) }))
        }
        "ble.write" => write(app, call),
        "ble.readDescriptor" | "ble.writeDescriptor" => descriptor(app, call),
        "ble.notifyStart" | "ble.notifyStop" => notify(app, call, call.method == "ble.notifyStart"),
        "ble.readRssi" => {
            let device = address(call)?;
            let s = state();
            let path = device_path(&s.objects, &device).ok_or_else(|| failed("not connected"))?;
            linked(&s, app, &path)?;
            let rssi = s.objects.get(&path).and_then(|ifaces| ifaces.get(DEVICE)).and_then(|p| prop::<i16>(p, "RSSI"));
            rssi.map(|rssi| json!({ "rssi": rssi }))
                .ok_or_else(|| failed("the signal strength of the device is not known yet"))
        }
        "ble.advertiseStart" | "ble.serverAddService" => {
            host(app, &adapter)?;
            if call.method == "ble.advertiseStart" {
                advertise(app, call, &bus, &adapter)
            } else {
                add_service(app, call, &bus, &adapter)
            }
        }
        "ble.advertiseStop" => {
            advertise_stop(app, &bus, &adapter);
            Ok(Value::Null)
        }
        "ble.serverRemoveService" | "ble.serverClear" => {
            let one = match call.method {
                "ble.serverClear" => None,
                _ => Some(uuid(text(call.args, "uuid")?)?),
            };
            remove_services(app, &bus, &adapter, one)
        }
        "ble.serverNotify" => server_notify(app, call, &bus),
        "ble.serverRespond" => respond(app, call),
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

fn state_of(app: &str) -> Outcome {
    let bus = bus().ok();
    let s = state();
    let adapter = adapter_of(&s.objects);
    let available = bus.is_some() && adapter.is_some();
    let enabled = adapter.as_ref().is_some_and(|(_, on)| *on);
    let manager = adapter.as_ref().and_then(|(path, _)| s.objects.get(path)?.get(ADVERTISING_MANAGER).cloned());
    let slots = manager.as_ref().and_then(|m| prop::<u8>(m, "SupportedInstances")).unwrap_or(0);
    let mut out = json!({
        "available": available,
        "enabled": enabled,
        "emulator": false,
        "leSupported": available,
        "advertisingSupported": slots > 0,
        "offloadedFiltering": false,
        "offloadedScanBatching": false,
        "multipleAdvertisement": slots > 1,
    });
    if s.host.as_deref() == Some(app) || s.scan.as_ref().is_some_and(|scan| scan.app == app) {
        out["radioOwner"] = json!(true);
    }
    Ok(out)
}

/// The characteristic a call names, with the app's link checked, and the bus to call it on.
fn locate(app: &str, call: &Call) -> Result<(String, Connection), BridgeError> {
    let device = address(call)?;
    let service = uuid(text(call.args, "service")?)?;
    let characteristic = uuid(text(call.args, "characteristic")?)?;
    let bus = bus()?;
    let s = state();
    let path = device_path(&s.objects, &device).ok_or_else(|| failed("not connected"))?;
    linked(&s, app, &path)?;
    Ok((characteristic_path(&s.objects, &path, &service, &characteristic)?, bus))
}

fn scan(app: &str, call: &Call, bus: &Connection, adapter: &str) -> Outcome {
    let mut filters: Vec<Filter> = Vec::new();
    for filter in call.args.get("filters").and_then(Value::as_array).into_iter().flatten() {
        filters.push(Filter::read(filter)?);
    }
    let services = call.args.get("serviceUuids").and_then(Value::as_array).into_iter().flatten();
    for service in services {
        let id = uuid(service.as_str().unwrap_or(""))?;
        filters.push(Filter { service: Some(id), ..Filter::default() });
    }
    // BlueZ sends one result per device when duplicates are off, as Android's "first" callback does.
    let once = call.args.get("options").and_then(|o| o.get("callbackType")) == Some(&json!("first"));
    let id = {
        let mut s = state();
        s.scans += 1;
        s.scans
    };
    // The flusher starts first: if it cannot start, nothing has changed yet. A flusher of a scan that did not start
    // finds that it is not the current scan and ends.
    thread::Builder::new()
        .name("ble-scan-flush".into())
        .spawn(move || flush_scan(id))
        .map_err(|_| failed("the scan could not start a thread"))?;
    let (previous, adapter_path) = {
        let mut s = state();
        if s.scan.as_ref().is_some_and(|scan| scan.app != app) {
            return Err(BridgeError::new("in_use", "Another app is scanning"));
        }
        let scan = Scan { id, app: app.into(), filters, adapter: adapter.into(), sent: HashMap::new() };
        let previous = s.scan.replace(scan);
        (previous, adapter.to_string())
    };
    let filter: HashMap<&str, Variant> = HashMap::from([
        ("Transport", Variant::from("le")),
        ("DuplicateData", Variant::from(!once)),
    ]);
    let started = bluez::<()>(bus, &adapter_path, ADAPTER, "SetDiscoveryFilter", &(filter))
        .and_then(|()| match Proxy::new(bus, BLUEZ, adapter_path.as_str(), ADAPTER)
            .map_err(failure)?
            .call::<_, _, ()>("StartDiscovery", &())
        {
            Ok(()) => Ok(()),
            // BlueZ answers so when this program already scans; the filter above was set for it.
            Err(zbus::Error::MethodError(name, _, _)) if name.as_str().ends_with("InProgress") => Ok(()),
            Err(e) => Err(failure(e)),
        });
    if let Err(e) = started {
        let mut s = state();
        if s.scan.as_ref().is_some_and(|scan| scan.app == app) {
            s.scan = previous;
        }
        return Err(e);
    }
    Ok(Value::Null)
}

fn stop_scan(bus: &Connection, app: &str) {
    let taken = {
        let mut s = state();
        match &s.scan {
            Some(scan) if scan.app == app => s.scan.take().map(|scan| scan.adapter),
            _ => None,
        }
    };
    if let Some(adapter) = taken {
        // Nothing to report when BlueZ has already stopped it.
        let _ = bluez::<()>(bus, &adapter, ADAPTER, "StopDiscovery", &());
    }
}

fn connect(app: &str, bus: &Connection, device: &str) -> Outcome {
    let path = {
        let mut s = state();
        let path = device_path(&s.objects, device).ok_or_else(|| failed("unknown device: scan for it first"))?;
        if let Some(link) = s.links.get(&path) {
            if link.app != app {
                return Err(BridgeError::new("in_use", "Another app is connected to this device"));
            }
        }
        let connected = s.objects.get(&path).and_then(|i| i.get(DEVICE)).and_then(|p| prop::<bool>(p, "Connected"));
        if connected == Some(true) && s.links.contains_key(&path) {
            return Ok(Value::Null);
        }
        s.links.insert(path.clone(), Link { app: app.into(), ours: connected != Some(true) });
        path
    };
    let proxy = Proxy::new(bus, BLUEZ, path.as_str(), DEVICE).map_err(failure)?;
    match proxy.call::<_, _, ()>("Connect", &()) {
        Ok(()) => {}
        // Already connected is what the app asked for.
        Err(zbus::Error::MethodError(name, _, _)) if name.as_str().ends_with("AlreadyConnected") => {}
        Err(e) => {
            let mut s = state();
            if s.links.get(&path).is_some_and(|l| l.app == app) {
                s.links.remove(&path);
            }
            return Err(failure(e));
        }
    }
    wait_resolved(app, &path, bus)?;
    Ok(Value::Null)
}

/// Waits until BlueZ has read the device's services, as ble.discover needs. Ends the link when it never does.
fn wait_resolved(app: &str, path: &str, bus: &Connection) -> Result<(), BridgeError> {
    let until = Instant::now() + CONNECT_WAIT;
    loop {
        let (resolved, linked_now) = {
            let s = state();
            let resolved = s.objects.get(path).and_then(|i| i.get(DEVICE))
                .and_then(|p| prop::<bool>(p, "ServicesResolved"));
            (resolved == Some(true), s.links.get(path).is_some_and(|l| l.app == app))
        };
        if !linked_now {
            return Err(failed("the device disconnected"));
        }
        if resolved {
            return Ok(());
        }
        if Instant::now() > until {
            let _ = disconnect_link(bus, path, app);
            return Err(failed("the device did not answer in time"));
        }
        thread::sleep(Duration::from_millis(100));
    }
}

/// Drops the app's link. A device the app connected is disconnected; one that was connected before is only let go.
fn disconnect_link(bus: &Connection, path: &str, app: &str) -> Result<(), BridgeError> {
    let ours = {
        let mut s = state();
        match s.links.get(path) {
            Some(link) if link.app == app => {
                let ours = link.ours;
                if !ours {
                    s.links.remove(path);
                }
                ours
            }
            _ => return Ok(()),
        }
    };
    if ours {
        if let Err(e) = bluez::<()>(bus, path, DEVICE, "Disconnect", &()) {
            // The link is over already; BlueZ would only say so.
            let mut s = state();
            if s.links.get(path).is_some_and(|l| l.app == app) {
                s.links.remove(path);
                drop(s);
                send(vec![(app.into(), "ble.connection", connection_json(path, false))]);
            }
            return Err(e);
        }
    }
    Ok(())
}

fn disconnect(app: &str, bus: &Connection, device: &str) -> Outcome {
    let path = {
        let s = state();
        let path = device_path(&s.objects, device).ok_or_else(|| failed("not connected"))?;
        linked(&s, app, &path)?;
        path
    };
    disconnect_link(bus, &path, app)?;
    Ok(Value::Null)
}

fn discover(app: &str, device: &str) -> Outcome {
    let bus = bus()?;
    let path = {
        let s = state();
        let path = device_path(&s.objects, device).ok_or_else(|| failed("not connected"))?;
        linked(&s, app, &path)?;
        path
    };
    wait_resolved(app, &path, &bus)?;
    // BlueZ reports the MTU of a characteristic only once it has acquired it; the ATT default is 23 until then.
    let mtu = {
        let s = state();
        s.objects
            .iter()
            .filter(|(p, _)| under(p, &path))
            .filter_map(|(_, ifaces)| ifaces.get(GATT_CHARACTERISTIC))
            .find_map(|c| prop::<u16>(c, "MTU"))
            .unwrap_or(23)
    };
    send(vec![(app.into(), "ble.mtu", json!({ "deviceId": device, "mtu": mtu }))]);
    Ok(Value::Null)
}

fn write(app: &str, call: &Call) -> Outcome {
    let data = bytes(call.args, "data")?;
    // BlueZ has no signed writes, so the app gets the error rather than an unsigned write.
    let kind = match call.args.get("writeType").and_then(Value::as_str) {
        Some("signed") => return Err(BridgeError::new("unsupported", "Linux does not send signed writes")),
        Some("noResponse") => "command",
        _ => "request",
    };
    let (path, bus) = locate(app, call)?;
    let options = HashMap::from([("type".to_string(), Variant::from(kind))]);
    bluez::<()>(&bus, &path, GATT_CHARACTERISTIC, "WriteValue", &(data, options))?;
    Ok(Value::Null)
}

fn descriptor(app: &str, call: &Call) -> Outcome {
    let descriptor = uuid(text(call.args, "descriptor")?)?;
    let data = if call.method == "ble.writeDescriptor" { Some(bytes(call.args, "data")?) } else { None };
    // BlueZ switches notifications itself, so the notification descriptor is answered by StartNotify and StopNotify.
    let (path, bus) = locate(app, call)?;
    if descriptor == uuid("2902")? {
        return match data {
            Some(data) => notify_path(&bus, &path, data.first().is_some_and(|b| *b != 0)).map(|()| Value::Null),
            None => {
                let on = state().objects.get(&path).and_then(|i| i.get(GATT_CHARACTERISTIC))
                    .and_then(|p| prop::<bool>(p, "Notifying")).unwrap_or(false);
                Ok(json!({ "data": wire(if on { &[1, 0] } else { &[0, 0] }) }))
            }
        };
    }
    let found = {
        let s = state();
        descriptor_path(&s.objects, &path, &descriptor)?
    };
    match data {
        Some(data) => {
            bluez::<()>(&bus, &found, GATT_DESCRIPTOR, "WriteValue", &(data, HashMap::<String, Variant>::new()))?;
            Ok(Value::Null)
        }
        None => {
            let value: Vec<u8> =
                bluez(&bus, &found, GATT_DESCRIPTOR, "ReadValue", &(HashMap::<String, Variant>::new()))?;
            Ok(json!({ "data": wire(&value) }))
        }
    }
}

fn notify(app: &str, call: &Call, on: bool) -> Outcome {
    let (path, bus) = locate(app, call)?;
    notify_path(&bus, &path, on)?;
    Ok(Value::Null)
}

/// Turns notifications of a characteristic on or off. A switch that is already where it should be is a success.
fn notify_path(bus: &Connection, path: &str, on: bool) -> Result<(), BridgeError> {
    let now = state().objects.get(path).and_then(|i| i.get(GATT_CHARACTERISTIC))
        .and_then(|p| prop::<bool>(p, "Notifying"));
    if now == Some(on) {
        return Ok(());
    }
    let method = if on { "StartNotify" } else { "StopNotify" };
    bluez::<()>(bus, path, GATT_CHARACTERISTIC, method, &())
}

// ---- the Mac-style peripheral role on BlueZ ----

/// Makes `app` the one that exports services and advertises.
fn host(app: &str, adapter: &str) -> Result<(), BridgeError> {
    let mut s = state();
    if s.host.as_deref().is_some_and(|other| other != app) {
        return Err(BridgeError::new("in_use", "Another app is using Bluetooth as a peripheral"));
    }
    let has_gatt = s.objects.get(adapter).is_some_and(|i| i.contains_key(GATT_MANAGER));
    if !has_gatt {
        return Err(BridgeError::new("unavailable", "BlueZ has no GATT server on this adapter"));
    }
    s.host = Some(app.into());
    Ok(())
}

/// The bytes of a `{"$bytes": "..."}` value, as the bridge sends them.
fn raw(value: &Value) -> Result<Vec<u8>, BridgeError> {
    let encoded = value.get("$bytes").and_then(Value::as_str).ok_or_else(|| invalid("a value must be bytes"))?;
    let object = Map::from_iter([("data".to_string(), json!({ "$bytes": encoded }))]);
    bytes(&object, "data")
}

fn advertise(app: &str, call: &Call, bus: &Connection, adapter: &str) -> Outcome {
    let services = call.args.get("serviceUuids").and_then(Value::as_array).into_iter().flatten();
    let services: Vec<String> = services.map(|u| uuid(u.as_str().unwrap_or(""))).collect::<Result<_, _>>()?;
    let mut manufacturer: HashMap<u16, Variant<'static>> = HashMap::new();
    if let Some(data) = call.args.get("manufacturerData").filter(|v| !v.is_null()) {
        let id = int(call.args, "manufacturerId")?.ok_or_else(|| invalid("manufacturerData needs manufacturerId"))?;
        let id = u16::try_from(id).map_err(|_| invalid("manufacturerId is 0 to 65535"))?;
        manufacturer.insert(id, Variant::new(raw(data)?));
    }
    let mut data: HashMap<String, Variant<'static>> = HashMap::new();
    for (id, value) in call.args.get("serviceData").and_then(Value::as_object).into_iter().flatten() {
        data.insert(uuid(id)?, Variant::new(raw(value)?));
    }
    let local_name = if call.args.get("includeDeviceName") == Some(&json!(true)) {
        std::fs::read_to_string("/proc/sys/kernel/hostname").map(|n| n.trim().to_string()).unwrap_or_default()
    } else {
        String::new()
    };
    let includes = if call.args.get("includeTxPower") == Some(&json!(true)) {
        vec!["tx-power".to_string()]
    } else {
        vec![]
    };
    let kind = if call.args.get("connectable") == Some(&json!(false)) { "broadcast" } else { "peripheral" };
    // BlueZ stops the advertisement by itself after this many seconds; 0 means it runs until it is stopped.
    let timeout = match int(call.args, "timeoutMs")?.filter(|ms| *ms > 0) {
        Some(ms) => u16::try_from((ms + 999) / 1000).unwrap_or(u16::MAX).min(180),
        None => 0,
    };
    let advertisement = Advertisement {
        kind: kind.into(),
        services,
        manufacturer,
        data,
        local_name,
        includes,
        timeout,
    };
    // Replace an advertisement of this app that runs already.
    advertise_stop(app, bus, adapter);
    // BlueZ may have ended the last advertisement itself, and then its object is still here; it is ours to replace.
    let _ = bus.object_server().remove::<Advertisement, _>(ADVERTISEMENT);
    // BlueZ keeps the registration of the last advertisement, even when it has ended it; BlueZ refuses a second one.
    let held = state().advertised_at.take();
    if let (Some(held), Ok(path)) = (held, ObjectPath::from_static_str(ADVERTISEMENT)) {
        let _ = bluez::<()>(bus, &held, ADVERTISING_MANAGER, "UnregisterAdvertisement", &(path,));
    }
    let exported = bus.object_server().at(ADVERTISEMENT, advertisement).map_err(failure)?;
    if !exported {
        return Err(failed("the advertisement is already exported"));
    }
    let registered: Result<(), BridgeError> = bluez::<()>(
        bus,
        adapter,
        ADVERTISING_MANAGER,
        "RegisterAdvertisement",
        &(
            ObjectPath::from_static_str(ADVERTISEMENT).map_err(|e| failed(e.to_string()))?,
            HashMap::<String, Variant>::new(),
        ),
    );
    if let Err(e) = registered {
        let _ = bus.object_server().remove::<Advertisement, _>(ADVERTISEMENT);
        send(vec![(app.into(), "ble.advertise", json!({ "started": false }))]);
        return Err(e);
    }
    {
        let mut s = state();
        s.advertising = true;
        s.advertised_at = Some(adapter.into());
    }
    send(vec![(app.into(), "ble.advertise", json!({ "started": true }))]);
    Ok(Value::Null)
}

fn advertise_stop(app: &str, bus: &Connection, adapter: &str) {
    let was = {
        let mut s = state();
        if s.host.as_deref() != Some(app) || !s.advertising {
            return;
        }
        s.advertising = false;
        s.advertised_at = None;
        if s.services.is_empty() {
            s.host = None;
        }
        true
    };
    if was {
        if let Ok(path) = ObjectPath::from_static_str(ADVERTISEMENT) {
            let _ = bluez::<()>(bus, adapter, ADVERTISING_MANAGER, "UnregisterAdvertisement", &(path,));
        }
        let _ = bus.object_server().remove::<Advertisement, _>(ADVERTISEMENT);
    }
}

/// A characteristic's flags from the names a call gives. Properties default to read, write and notify; permissions to
/// the plain ones, which BlueZ needs no flag for.
fn flags(properties: Option<&Value>, permissions: Option<&Value>) -> Result<Vec<String>, BridgeError> {
    bits(properties, &PROPERTIES, 0)?;
    bits(permissions, &PERMISSIONS, 0)?;
    let names = |v: Option<&Value>, default: &[&str]| -> Vec<String> {
        match v.and_then(Value::as_array) {
            Some(list) => list.iter().filter_map(|n| n.as_str().map(str::to_string)).collect(),
            None => default.iter().map(|s| s.to_string()).collect(),
        }
    };
    let mut out: Vec<String> = Vec::new();
    for name in names(properties, &["read", "write", "notify"]) {
        let flag = match name.as_str() {
            "writeNoResponse" | "writeWithoutResponse" => "write-without-response".to_string(),
            "signed" => "authenticated-signed-writes".to_string(),
            "extended" => "extended-properties".to_string(),
            _ => name,
        };
        if !out.contains(&flag) {
            out.push(flag);
        }
    }
    for name in names(permissions, &[]) {
        let flag = match name.as_str() {
            "readEncrypted" => "encrypt-read",
            "writeEncrypted" => "encrypt-write",
            _ => continue,
        };
        if !out.iter().any(|f| f == flag) {
            out.push(flag.to_string());
        }
    }
    Ok(out)
}

/// Adds a service to the host's services, and registers them all again: BlueZ takes a new set only that way.
fn add_service(app: &str, call: &Call, bus: &Connection, adapter: &str) -> Outcome {
    let id = call.args.get("uuid").or_else(|| call.args.get("service")).and_then(Value::as_str);
    let id = uuid(id.ok_or_else(|| invalid("uuid required"))?)?;
    let primary = call.args.get("type").and_then(Value::as_str) != Some("secondary");
    let mut characteristics = Vec::new();
    for c in call.args.get("characteristics").and_then(Value::as_array).into_iter().flatten() {
        let args = c.as_object().ok_or_else(|| invalid("a characteristic is an object"))?;
        let value = match args.get("value").filter(|v| !v.is_null()) {
            Some(v) => raw(v)?,
            None => vec![],
        };
        let mut descriptors = Vec::new();
        for d in args.get("descriptors").and_then(Value::as_array).into_iter().flatten() {
            let (did, dvalue) = match d {
                Value::String(id) => (uuid(id)?, vec![]),
                Value::Object(o) => {
                    let dvalue = match o.get("value").filter(|v| !v.is_null()) {
                        Some(v) => raw(v)?,
                        None => vec![],
                    };
                    let name = o.get("uuid").and_then(Value::as_str);
                    let id = uuid(name.ok_or_else(|| invalid("a descriptor needs a uuid"))?)?;
                    (id, dvalue)
                }
                _ => return Err(invalid("a descriptor is a uuid or an object")),
            };
            // BlueZ makes the notification descriptor for a notifying characteristic itself.
            if did != uuid("2902")? {
                descriptors.push(Descriptor { uuid: did, value: Arc::new(Mutex::new(dvalue)) });
            }
        }
        characteristics.push(Chr {
            uuid: uuid(text(args, "uuid")?)?,
            flags: flags(c.get("properties"), c.get("permissions"))?,
            value: Arc::new(Mutex::new(value)),
            descriptors,
            path: String::new(),
        });
    }
    if characteristics.is_empty() {
        return Err(invalid("a service needs characteristics"));
    }
    let _change = change();
    let mut next = state().services.clone();
    if next.contains_key(&id) {
        return Ok(Value::Null);
    }
    next.insert(id.clone(), Service { primary, characteristics });
    let previous = state().services.clone();
    if let Err(e) = apply(bus, adapter, next) {
        // Put back what worked before; the page hears about this one only.
        let _ = apply(bus, adapter, previous);
        send(vec![(app.into(), "ble.serverService", json!({ "uuid": id, "status": 1, "ok": false }))]);
        return Err(e);
    }
    send(vec![(app.into(), "ble.serverService", json!({ "uuid": id, "status": 0, "ok": true }))]);
    Ok(Value::Null)
}

fn remove_services(app: &str, bus: &Connection, adapter: &str, one: Option<String>) -> Outcome {
    let _change = change();
    let mut next = {
        let s = state();
        if s.host.as_deref() != Some(app) {
            return Ok(Value::Null);
        }
        s.services.clone()
    };
    match &one {
        Some(id) => {
            if next.remove(id).is_none() {
                return Err(failed("no such service"));
            }
        }
        None => next.clear(),
    }
    let previous = state().services.clone();
    if let Err(e) = apply(bus, adapter, next) {
        let _ = apply(bus, adapter, previous);
        return Err(e);
    }
    let mut s = state();
    if s.services.is_empty() && !s.advertising {
        s.host = None;
    }
    Ok(Value::Null)
}

/// Exports `next` for BlueZ and registers it, after taking the old registration away.
fn apply(bus: &Connection, adapter: &str, mut next: BTreeMap<String, Service>) -> Result<(), BridgeError> {
    let (old, registered) = {
        let mut s = state();
        (std::mem::take(&mut s.exported), s.registered_at.take())
    };
    if let Some(registered) = registered {
        let root = ObjectPath::from_static_str(ROOT).map_err(|e| failed(e.to_string()))?;
        let _ = bluez::<()>(bus, &registered, GATT_MANAGER, "UnregisterApplication", &(root,));
    }
    unexport(bus, old);
    let mut exported = Vec::new();
    if let Err(e) = export(bus, &mut next, &mut exported) {
        unexport(bus, exported);
        return Err(e);
    }
    if next.is_empty() {
        let mut s = state();
        s.services = next;
        return Ok(());
    }
    let manager = bus.object_server().at(ROOT, ObjectManager).map_err(failure);
    if let Err(e) = manager.and_then(|added| added.then_some(()).ok_or_else(|| failed("the service path is taken"))) {
        unexport(bus, exported);
        return Err(e);
    }
    exported.push((ROOT.into(), Kind::Manager));
    let root = ObjectPath::from_static_str(ROOT).map_err(|e| failed(e.to_string()))?;
    let registration =
        bluez::<()>(bus, adapter, GATT_MANAGER, "RegisterApplication", &(root, HashMap::<String, Variant>::new()));
    if let Err(e) = registration {
        unexport(bus, exported);
        return Err(BridgeError::new(e.code, format!("BlueZ did not take the services: {}", e.message)));
    }
    let mut s = state();
    if !s.announced {
        // The adapter went off while BlueZ was being asked; what was exported now would be stale, so it goes.
        drop(s);
        unexport(bus, exported);
        return Err(failed("Bluetooth went off while the services were added"));
    }
    s.services = next;
    s.exported = exported;
    s.registered_at = Some(adapter.into());
    Ok(())
}

fn export(
    bus: &Connection,
    next: &mut BTreeMap<String, Service>,
    exported: &mut Vec<(String, Kind)>,
) -> Result<(), BridgeError> {
    let server = bus.object_server();
    for (si, (suuid, service)) in next.iter_mut().enumerate() {
        let spath = format!("{ROOT}/s{si}");
        let added = server
            .at(spath.as_str(), GattService { uuid: suuid.clone(), primary: service.primary })
            .map_err(failure)?;
        if !added {
            return Err(failed("the service path is taken"));
        }
        exported.push((spath.clone(), Kind::Service));
        let service_path = OwnedObjectPath::try_from(spath.clone()).map_err(|e| failed(e.to_string()))?;
        for (ci, chr) in service.characteristics.iter_mut().enumerate() {
            let cpath = format!("{spath}/c{ci}");
            let added = server
                .at(cpath.as_str(), GattCharacteristic {
                    uuid: chr.uuid.clone(),
                    service_uuid: suuid.clone(),
                    service: service_path.clone(),
                    flags: chr.flags.clone(),
                    value: chr.value.clone(),
                })
                .map_err(failure)?;
            if !added {
                return Err(failed("the characteristic path is taken"));
            }
            exported.push((cpath.clone(), Kind::Characteristic));
            let char_path = OwnedObjectPath::try_from(cpath.clone()).map_err(|e| failed(e.to_string()))?;
            for (di, d) in chr.descriptors.iter().enumerate() {
                let dpath = format!("{cpath}/d{di}");
                let added = server
                    .at(dpath.as_str(), GattDescriptor {
                        uuid: d.uuid.clone(),
                        characteristic: char_path.clone(),
                        value: d.value.clone(),
                        flags: DESCRIPTOR_FLAGS.iter().map(|f| f.to_string()).collect(),
                    })
                    .map_err(failure)?;
                if !added {
                    return Err(failed("the descriptor path is taken"));
                }
                exported.push((dpath, Kind::Descriptor));
            }
            chr.path = cpath;
        }
    }
    Ok(())
}

fn unexport(bus: &Connection, list: Vec<(String, Kind)>) {
    let server = bus.object_server();
    for (path, kind) in list.into_iter().rev() {
        let _ = match kind {
            Kind::Service => server.remove::<GattService, _>(path.as_str()),
            Kind::Characteristic => server.remove::<GattCharacteristic, _>(path.as_str()),
            Kind::Descriptor => server.remove::<GattDescriptor, _>(path.as_str()),
            Kind::Manager => server.remove::<ObjectManager, _>(path.as_str()),
            Kind::Advertisement => server.remove::<Advertisement, _>(path.as_str()),
        };
    }
}

fn server_notify(app: &str, call: &Call, bus: &Connection) -> Outcome {
    let service = uuid(text(call.args, "service")?)?;
    let characteristic = uuid(text(call.args, "characteristic")?)?;
    let data = bytes(call.args, "data")?;
    if call.args.get("deviceId").is_some_and(|d| !d.is_null()) {
        return Err(BridgeError::new("unsupported", "Linux sends a notification to every subscribed device, not one"));
    }
    let path = {
        let s = state();
        if s.host.as_deref() != Some(app) {
            return Err(failed("add the service first"));
        }
        let chr = s
            .services
            .get(&service)
            .and_then(|svc| svc.characteristics.iter().find(|c| c.uuid == characteristic))
            .ok_or_else(|| failed("no such characteristic"))?;
        *held(&chr.value) = data.clone();
        chr.path.clone()
    };
    // BlueZ does not say how many devices got it: this counts the change it was given.
    let changed: HashMap<&str, Variant> = HashMap::from([("Value", Variant::new(data))]);
    bus.emit_signal(
        None::<()>,
        path.as_str(),
        "org.freedesktop.DBus.Properties",
        "PropertiesChanged",
        &(GATT_CHARACTERISTIC, changed, Vec::<&str>::new()),
    )
    .map_err(failure)?;
    Ok(json!({ "sent": 1 }))
}

fn respond(app: &str, call: &Call) -> Outcome {
    let id = text(call.args, "requestId")?;
    let status = int(call.args, "status")?.unwrap_or(0);
    let status = u8::try_from(status).map_err(|_| invalid("status is 0 to 255"))?;
    let waiting = {
        let mut s = state();
        if s.host.as_deref() != Some(app) {
            return Err(failed("unknown requestId"));
        }
        s.pending.remove(id)
    };
    let waiting = waiting.ok_or_else(|| failed("unknown requestId"))?;
    // The page may have given up on it already; then there is nothing left to answer.
    waiting.finish(Some(status));
    Ok(Value::Null)
}

/// The answer a write that needs one is waiting for: the page's `serverRespond`, or the timer when none comes.
struct Waiter {
    /// The remote device whose write this is; its share of the pending writes counts this.
    device: String,
    inner: Mutex<WaitState>,
}

#[derive(Default)]
struct WaitState {
    // None: not answered yet. Some(None): no answer in time. Some(Some(status)): the page's answer.
    answer: Option<Option<u8>>,
    waker: Option<Waker>,
}

impl Waiter {
    /// The first answer wins; later ones are ignored.
    fn finish(&self, answer: Option<u8>) {
        let mut s = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        if s.answer.is_some() {
            return;
        }
        s.answer = Some(answer);
        if let Some(waker) = s.waker.take() {
            waker.wake();
        }
    }
}

/// Awaiting a Waiter does not hold a thread, so BlueZ's other requests to the same service still get served.
struct Wait(Arc<Waiter>);

impl Future for Wait {
    type Output = Option<u8>;

    fn poll(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Option<u8>> {
        let mut s = self.0.inner.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(answer) = s.answer {
            return Poll::Ready(answer);
        }
        s.waker = Some(cx.waker().clone());
        Poll::Pending
    }
}

/// A value the page can read and write, shared by the service and the server's own reads.
fn store(value: &Mutex<Vec<u8>>, offset: usize, data: &[u8]) {
    let mut stored = held(value);
    stored.truncate(offset);
    stored.extend_from_slice(data);
}

/// The wait timers: a queue of deadlines, run by one thread. A thread per write would let a remote device start
/// threads at will, so each wait is only an entry here.
type Timer = (Instant, Weak<Waiter>);
static TIMERS: Mutex<Option<mpsc::Sender<Timer>>> = Mutex::new(None);

/// Queues the end of `waiter`'s wait after ANSWER_WAIT. The thread that runs the queue starts on first use.
fn start_timer(waiter: &Arc<Waiter>) -> Result<(), zbus::fdo::Error> {
    let mut slot = TIMERS.lock().unwrap_or_else(|e| e.into_inner());
    if slot.is_none() {
        let (sender, timers) = mpsc::channel();
        thread::Builder::new()
            .name("ble-answer-timers".into())
            .spawn(move || run_timers(timers))
            .map_err(|_| zbus::fdo::Error::Failed("the answer timer could not start".into()))?;
        *slot = Some(sender);
    }
    let Some(sender) = slot.as_ref() else {
        return Err(zbus::fdo::Error::Failed("the answer timer is not running".into()));
    };
    if sender.send((Instant::now() + ANSWER_WAIT, Arc::downgrade(waiter))).is_err() {
        // The thread is gone; the next write starts a new one.
        *slot = None;
        return Err(zbus::fdo::Error::Failed("the answer timer stopped".into()));
    }
    Ok(())
}

/// Ends each wait whose time is up. A wait the page answered, or whose write has ended, needs nothing more.
fn run_timers(timers: mpsc::Receiver<Timer>) {
    let mut queue: Vec<(Instant, Weak<Waiter>)> = Vec::new();
    loop {
        queue.retain(|(_, waiter)| waiter.strong_count() > 0);
        let received = match queue.iter().map(|(at, _)| *at).min() {
            Some(at) => timers.recv_timeout(at.saturating_duration_since(Instant::now())),
            None => timers.recv().map_err(|_| RecvTimeoutError::Disconnected),
        };
        match received {
            Ok(entry) => queue.push(entry),
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => return,
        }
        let now = Instant::now();
        let (due, later): (Vec<_>, Vec<_>) = queue.into_iter().partition(|(at, _)| *at <= now);
        queue = later;
        for (_, waiter) in due {
            if let Some(waiter) = waiter.upgrade() {
                waiter.finish(None);
            }
        }
    }
}

/// What a remote device asked of one of our characteristics: the page is told, and answers when the write needs it.
async fn remote_write(
    service: &str,
    characteristic: &str,
    offset: usize,
    data: Vec<u8>,
    device: &str,
    needs_answer: bool,
) -> Result<(), zbus::fdo::Error> {
    let waiter = Arc::new(Waiter { device: device.into(), inner: Mutex::default() });
    if needs_answer {
        start_timer(&waiter)?;
    }
    let (app, request, payload) = {
        let mut s = state();
        let Some(app) = s.host.clone() else {
            return Err(zbus::fdo::Error::Failed("no app serves Bluetooth services".into()));
        };
        s.requests += 1;
        let id = format!("{device}:{}", s.requests);
        if needs_answer {
            let from_device = s.pending.values().filter(|w| w.device == device).count();
            if s.pending.len() >= MAX_PENDING || from_device >= MAX_PENDING_PER_DEVICE {
                return Err(zbus::fdo::Error::Failed("the app is busy".into()));
            }
            s.pending.insert(id.clone(), waiter.clone());
        }
        let payload = json!({
            "requestId": id, "deviceId": device, "service": service, "characteristic": characteristic,
            "offset": offset, "data": wire(&data), "prepared": false, "responseNeeded": needs_answer,
        });
        (app, id, payload)
    };
    send(vec![(app, "ble.serverWriteRequest", payload)]);
    if !needs_answer {
        return Ok(());
    }
    // The timer only ends the wait; if the page answers first, its answer stands.
    let answer = Wait(waiter).await;
    state().pending.remove(&request);
    match answer {
        Some(0) => Ok(()),
        Some(code) => Err(zbus::fdo::Error::Failed(format!("the app answered with status {code}"))),
        None => Err(zbus::fdo::Error::Failed("the app did not answer in time".into())),
    }
}

/// The device a BlueZ request came from: its option "device" is the object path of its device.
fn device_option(options: &HashMap<String, OwnedValue>) -> String {
    options
        .get("device")
        .cloned()
        .and_then(|v| OwnedObjectPath::try_from(v).ok())
        .and_then(|p| address_of(p.as_str()))
        .unwrap_or_default()
}

/// A service of ours as BlueZ exports it: its UUID and primary flag.
#[derive(Clone)]
struct GattService {
    uuid: String,
    primary: bool,
}

#[interface(name = "org.bluez.GattService1")]
impl GattService {
    #[zbus(property, name = "UUID")]
    fn uuid(&self) -> String {
        self.uuid.clone()
    }

    #[zbus(property, name = "Primary")]
    fn primary(&self) -> bool {
        self.primary
    }
}

/// A characteristic of ours. Reads are answered from the stored value, as on Android and macOS; writes go to the page.
struct GattCharacteristic {
    uuid: String,
    service_uuid: String,
    service: OwnedObjectPath,
    flags: Vec<String>,
    value: Arc<Mutex<Vec<u8>>>,
}

#[interface(name = "org.bluez.GattCharacteristic1")]
impl GattCharacteristic {
    #[zbus(property, name = "UUID")]
    fn uuid(&self) -> String {
        self.uuid.clone()
    }

    #[zbus(property, name = "Service")]
    fn service(&self) -> OwnedObjectPath {
        self.service.clone()
    }

    #[zbus(property, name = "Flags")]
    fn flags(&self) -> Vec<String> {
        self.flags.clone()
    }

    #[zbus(property, name = "Value")]
    fn value(&self) -> Vec<u8> {
        held(&self.value).clone()
    }

    fn read_value(&self, options: HashMap<String, OwnedValue>) -> zbus::fdo::Result<Vec<u8>> {
        let offset = options.get("offset").cloned().and_then(|v| u16::try_from(v).ok()).unwrap_or(0) as usize;
        let value = held(&self.value).clone();
        let rest = value.get(offset..).ok_or_else(|| zbus::fdo::Error::Failed("Invalid offset".into()))?.to_vec();
        let host = state().host.clone();
        if let Some(app) = host {
            let payload = json!({
                "deviceId": device_option(&options), "service": self.service_uuid, "characteristic": self.uuid,
                "offset": offset, "auto": true,
            });
            send(vec![(app, "ble.serverReadRequest", payload)]);
        }
        Ok(rest)
    }

    // Async so that a write waiting for the page's answer does not hold up BlueZ's other requests.
    async fn write_value(&self, value: Vec<u8>, options: HashMap<String, OwnedValue>) -> zbus::fdo::Result<()> {
        let offset = options.get("offset").cloned().and_then(|v| u16::try_from(v).ok()).unwrap_or(0) as usize;
        store(&self.value, offset, &value);
        let kind = options.get("type").cloned().and_then(|v| String::try_from(v).ok()).unwrap_or_default();
        remote_write(&self.service_uuid, &self.uuid, offset, value, &device_option(&options), kind != "command").await
    }

    /// BlueZ does not say which device subscribes, so the page gets no subscription event; notifications go to all.
    fn start_notify(&self) -> zbus::fdo::Result<()> {
        Ok(())
    }

    fn stop_notify(&self) -> zbus::fdo::Result<()> {
        Ok(())
    }
}

/// A descriptor of ours, stored as the page set it.
struct GattDescriptor {
    uuid: String,
    characteristic: OwnedObjectPath,
    value: Arc<Mutex<Vec<u8>>>,
    flags: Vec<String>,
}

#[interface(name = "org.bluez.GattDescriptor1")]
impl GattDescriptor {
    #[zbus(property, name = "UUID")]
    fn uuid(&self) -> String {
        self.uuid.clone()
    }

    #[zbus(property, name = "Characteristic")]
    fn characteristic(&self) -> OwnedObjectPath {
        self.characteristic.clone()
    }

    #[zbus(property, name = "Flags")]
    fn flags(&self) -> Vec<String> {
        self.flags.clone()
    }

    #[zbus(property, name = "Value")]
    fn value(&self) -> Vec<u8> {
        held(&self.value).clone()
    }

    fn read_value(&self, _options: HashMap<String, OwnedValue>) -> zbus::fdo::Result<Vec<u8>> {
        Ok(held(&self.value).clone())
    }

    fn write_value(&self, value: Vec<u8>, _options: HashMap<String, OwnedValue>) -> zbus::fdo::Result<()> {
        store(&self.value, 0, &value);
        Ok(())
    }
}

/// The advertisement this app runs. BlueZ calls Release when it ends it, for example after its timeout.
struct Advertisement {
    kind: String,
    services: Vec<String>,
    manufacturer: HashMap<u16, Variant<'static>>,
    data: HashMap<String, Variant<'static>>,
    local_name: String,
    includes: Vec<String>,
    timeout: u16,
}

#[interface(name = "org.bluez.LEAdvertisement1")]
impl Advertisement {
    #[zbus(property, name = "Type")]
    fn kind(&self) -> String {
        self.kind.clone()
    }

    #[zbus(property, name = "ServiceUUIDs")]
    fn service_uuids(&self) -> Vec<String> {
        self.services.clone()
    }

    #[zbus(property, name = "ManufacturerData")]
    fn manufacturer_data(&self) -> HashMap<u16, Variant<'static>> {
        self.manufacturer.clone()
    }

    #[zbus(property, name = "ServiceData")]
    fn service_data(&self) -> HashMap<String, Variant<'static>> {
        self.data.clone()
    }

    #[zbus(property, name = "LocalName")]
    fn local_name(&self) -> String {
        self.local_name.clone()
    }

    #[zbus(property, name = "Includes")]
    fn includes(&self) -> Vec<String> {
        self.includes.clone()
    }

    #[zbus(property, name = "Timeout")]
    fn timeout(&self) -> u16 {
        self.timeout
    }

    /// BlueZ ends the advertisement. The object stays exported until the next one replaces it.
    fn release(&self) {
        let mut s = state();
        if s.advertising {
            s.advertising = false;
            if s.services.is_empty() {
                s.host = None;
            }
        }
    }
}

// ---- release ----

/// Ends what the app holds: its scan, its links and its part as the peripheral. Called when its page closes or
/// reloads; it returns at once and does the BlueZ calls on a thread of its own, and it is safe to call twice.
pub fn release(app: &str) {
    let app = app.to_string();
    thread::spawn(move || {
        let bus = match BUS.lock().unwrap_or_else(|e| e.into_inner()).clone() {
            Some(bus) => bus,
            None => return,
        };
        let adapter = adapter_of(&state().objects).map(|(path, _)| path);
        if let Some(adapter) = &adapter {
            advertise_stop(&app, &bus, adapter);
        }
        stop_scan(&bus, &app);
        let links: Vec<String> = state().links.iter().filter(|(_, l)| l.app == app).map(|(p, _)| p.clone()).collect();
        for path in links {
            let _ = disconnect_link(&bus, &path, &app);
        }
        let host_here = state().host.as_deref() == Some(app.as_str());
        if let (true, Some(adapter)) = (host_here, &adapter) {
            let _ = remove_services(&app, &bus, adapter, None);
            let mut s = state();
            if s.host.as_deref() == Some(app.as_str()) {
                s.host = None;
            }
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    fn owned<T>(value: T) -> OwnedValue
    where
        Variant<'static>: From<T>,
    {
        OwnedValue::try_from(Variant::from(value)).expect("a plain value")
    }

    #[test]
    fn addresses_and_paths() {
        let device = "/org/bluez/hci0/dev_18_90_67_53_94_9E";
        assert_eq!(address_of(device).as_deref(), Some("18:90:67:53:94:9E"));
        assert_eq!(device_of(&format!("{device}/service0010/char0011")), Some(device));
        assert_eq!(device_of("/org/bluez/hci0"), None);
        assert!(under(&format!("{device}/service0010"), device));
        assert!(!under("/org/bluez/hci0/dev_18_90_67_53_94_9EX", device));
    }

    #[test]
    fn flags_follow_the_names() {
        assert_eq!(flags(None, None).unwrap(), ["read", "write", "notify"]);
        let props = json!(["read", "writeNoResponse"]);
        let perms = json!(["readEncrypted"]);
        assert_eq!(flags(Some(&props), Some(&perms)).unwrap(), ["read", "write-without-response", "encrypt-read"]);
        assert!(flags(Some(&json!(["reed"])), None).is_err());
        assert!(flags(None, Some(&json!(["sing"]))).is_err());
    }

    #[test]
    fn scan_results_come_from_the_properties() {
        let props: Props = HashMap::from([
            ("Name".to_string(), owned("Heart")),
            ("RSSI".to_string(), owned(-61i16)),
            ("Connectable".to_string(), owned(true)),
            ("UUIDs".to_string(), owned(vec!["0000180d-0000-1000-8000-00805f9b34fb".to_string()])),
        ]);
        let (seen, payload) = advertisement("18:90:67:53:94:9E", &props);
        assert_eq!(payload["rssi"], json!(-61));
        assert_eq!(payload["name"], json!("Heart"));
        assert_eq!(payload["serviceUuids"], json!(["0000180d-0000-1000-8000-00805f9b34fb"]));
        assert!(payload.get("txPower").is_none());
        let filter = Filter::read(&json!({ "services": ["180D"] })).unwrap();
        assert!(filter.fits(&seen));
        assert!(!Filter::read(&json!({ "name": "Other" })).unwrap().fits(&seen));
    }

    #[test]
    fn scan_results_come_at_most_five_a_second_per_device() {
        let ms = Duration::from_millis;
        let address = "18:90:67:53:94:9E";
        let mut scan = Scan {
            id: 1,
            app: "test".into(),
            filters: vec![],
            adapter: String::new(),
            sent: HashMap::new(),
        };
        let start = Instant::now();
        let with_rssi = |rssi: i16| -> Props { HashMap::from([("RSSI".to_string(), owned(rssi))]) };
        let rssi_of = |out: &Out| out.iter().map(|(_, _, payload)| payload["rssi"].clone()).collect::<Vec<_>>();

        // The first result of a device goes at once, and a second one within the interval is held.
        let mut out = Out::new();
        scan_result(&mut scan, address, &with_rssi(-70), start, &mut out);
        scan_result(&mut scan, address, &with_rssi(-71), start + ms(50), &mut out);
        assert_eq!(rssi_of(&out), [json!(-70)]);

        // Another device is not held back by the first.
        scan_result(&mut scan, "AA:BB:CC:DD:EE:FF", &with_rssi(-50), start + ms(50), &mut out);
        assert_eq!(out.len(), 2);

        // The flusher sends the newest held result once the interval has passed, and only the newest.
        out.clear();
        scan_result(&mut scan, address, &with_rssi(-72), start + ms(120), &mut out);
        scan.flush(start + ms(150), &mut out);
        assert!(out.is_empty(), "the interval since the last result has not passed");
        scan.flush(start + ms(200), &mut out);
        assert_eq!(rssi_of(&out), [json!(-72)]);

        // A device not seen for the record age loses its record.
        out.clear();
        scan.flush(start + SCAN_RECORD_AGE + ms(300), &mut out);
        assert!(scan.sent.is_empty());
    }

    #[test]
    fn one_timer_thread_ends_the_waits_that_are_due() {
        let (sender, timers) = mpsc::channel();
        thread::spawn(move || run_timers(timers));
        let waiter = Arc::new(Waiter { device: "18:90:67:53:94:9E".into(), inner: Mutex::default() });
        sender.send((Instant::now() + Duration::from_millis(20), Arc::downgrade(&waiter))).unwrap();
        let deadline = Instant::now() + Duration::from_secs(5);
        loop {
            let answer = waiter.inner.lock().unwrap().answer;
            if answer.is_some() {
                assert_eq!(answer, Some(None), "a wait that times out has no answer");
                break;
            }
            assert!(Instant::now() < deadline, "the timer did not end the wait");
            thread::sleep(Duration::from_millis(5));
        }
    }

    #[test]
    fn a_device_is_found_by_address() {
        let mut objects: Objects = HashMap::new();
        let path = "/org/bluez/hci0/dev_AA_BB_CC_DD_EE_FF".to_string();
        objects.insert(path.clone(), HashMap::from([(DEVICE.to_string(), HashMap::new())]));
        assert_eq!(device_path(&objects, "AA:BB:CC:DD:EE:FF"), Some(path));
        assert_eq!(device_path(&objects, "AA:BB:CC:DD:EE:00"), None);
    }

    #[test]
    fn adapters_prefer_the_powered_one() {
        let mut objects: Objects = HashMap::new();
        let off = HashMap::from([("Powered".to_string(), owned(false))]);
        let on = HashMap::from([("Powered".to_string(), owned(true))]);
        objects.insert("/org/bluez/hci0".into(), HashMap::from([(ADAPTER.to_string(), off)]));
        objects.insert("/org/bluez/hci1".into(), HashMap::from([(ADAPTER.to_string(), on)]));
        assert_eq!(adapter_of(&objects), Some(("/org/bluez/hci1".to_string(), true)));
        assert_eq!(adapter_of(&Objects::new()), None);
    }
}

#[cfg(test)]
mod live {
    //! Talks to BlueZ on this computer or in the test VM. The local test is `cargo test --lib live -- --ignored`
    //! (it connects to no device). The VM tests need two virtual controllers and the scripts in the VM: see the
    //! comment on each test.
    use super::*;
    use crate::{events::Message, store::Store, types::{App, Ui, WindowJob}};
    use base64::{engine::general_purpose::STANDARD, Engine as _};
    use std::{path::PathBuf, process::Command};

    const APP: &str = "live-test";
    const VM_SERVICE: &str = "12345678-1234-5678-1234-56789abcdef0";
    const VM_READ: &str = "12345678-1234-5678-1234-56789abcdef1";
    const VM_WRITE: &str = "12345678-1234-5678-1234-56789abcdef2";
    const VM_NOTIFY: &str = "12345678-1234-5678-1234-56789abcdef3";

    /// Every event that reached the test, by name, with its payload.
    static LOG: Mutex<Vec<(String, Value)>> = Mutex::new(Vec::new());

    fn log() -> MutexGuard<'static, Vec<(String, Value)>> {
        LOG.lock().unwrap_or_else(|e| e.into_inner())
    }

    struct NoUi;

    impl Ui for NoUi {
        fn ask_grant(&self, _: &App, _: &str, _: &str, _: &str) -> bool { false }
        fn ask_install(&self, _: &App) -> bool { false }
        fn ask_file_install(&self, _: &App, _: &str) -> bool { false }
        fn confirm(&self, _: &App, _: &str, _: &str) -> bool { false }
        fn last_tap(&self, _: &App) -> Option<Instant> { None }
        fn focus(&self, _: &App) {}
        fn window(&self, _: &App, _: WindowJob) -> bool { false }
        fn applied(&self, _: &str) -> Result<(), String> { Err("no app files in a test".into()) }
        fn open_app(&self, _: &str) -> Result<(), String> { Err("no windows in a test".into()) }
        fn pick_folder(&self, _: &App) -> Option<PathBuf> { None }
        fn pick_file(&self, _: &App, _: Vec<&'static str>) -> Option<PathBuf> { None }
        fn save_file(&self, _: &App, _: &str) -> Option<PathBuf> { None }
        fn on_main(&self, job: Box<dyn FnOnce() + Send>) { job() }
    }

    fn attach() {
        events::connect(|app, message| {
            if let (APP, Message::Event { name, payload }) = (app, message) {
                log().push((name, payload));
            }
        });
    }

    fn call(method: &str, args: Value) -> Outcome {
        let dir = tempfile::tempdir().expect("a temp dir");
        let store = Store::open(dir.path().join("data")).expect("a store");
        let app = App {
            id: APP.into(),
            name: "Live test".into(),
            start_url: "https://live.test/".into(),
            scope: "https://live.test/".into(),
            origin: "https://live.test".into(),
            capabilities: vec![],
        };
        let map = args.as_object().cloned().unwrap_or_default();
        invoke(&Call { app: &app, method, args: &map, store: &store, ui: &NoUi })
    }

    /// A call that must succeed.
    fn ok(method: &str, args: Value) -> Value {
        call(method, args).unwrap_or_else(|e| panic!("{method} failed: {} {}", e.code, e.message))
    }

    fn wire_of(bytes: &[u8]) -> Value {
        json!({ "$bytes": STANDARD.encode(bytes) })
    }

    fn unwire(value: &Value) -> Vec<u8> {
        STANDARD.decode(value["$bytes"].as_str().unwrap_or("")).unwrap_or_default()
    }

    /// The first event of `name` that `matches`, once it arrives or `seconds` have passed.
    fn wait_event(name: &str, seconds: u64, matches: impl Fn(&Value) -> bool) -> Option<Value> {
        let until = Instant::now() + Duration::from_secs(seconds);
        loop {
            let found = log().iter().find(|(n, p)| n == name && matches(p)).map(|(_, p)| p.clone());
            if found.is_some() || Instant::now() > until {
                return found;
            }
            thread::sleep(Duration::from_millis(50));
        }
    }

    /// Whether `condition` holds before `seconds` pass.
    fn wait_until(seconds: u64, condition: impl Fn() -> bool) -> bool {
        let until = Instant::now() + Duration::from_secs(seconds);
        while !condition() {
            if Instant::now() > until {
                return false;
            }
            thread::sleep(Duration::from_millis(50));
        }
        true
    }

    fn events_named(name: &str) -> usize {
        log().iter().filter(|(n, _)| n == name).count()
    }

    fn vm_dir() -> PathBuf {
        PathBuf::from(std::env::var("HOME").unwrap_or_default()).join("ble")
    }

    /// The address of the peripheral the VM script started, from ~/ble/peer.addr.
    fn peer() -> String {
        std::fs::read_to_string(vm_dir().join("peer.addr")).unwrap_or_default().trim().to_ascii_uppercase()
    }

    /// One BlueZ property, as busctl prints it.
    fn property(path: &str, iface: &str, name: &str) -> String {
        let out = Command::new("busctl").args(["--system", "get-property", BLUEZ, path, iface, name]).output();
        out.map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string()).unwrap_or_default()
    }

    fn wait_for(name: &str, seconds: u64) -> bool {
        wait_event(name, seconds, |_| true).is_some()
    }

    /// Local check on this computer: BlueZ takes our advertisement and service and ends them again. Connects to no
    /// device; run with `cargo test --lib live -- --ignored --nocapture`.
    #[test]
    #[ignore = "uses this computer's Bluetooth adapter"]
    fn live_scan_and_peripheral() {
        attach();
        let _ = bus().expect("BlueZ");
        let adapter = adapter_of(&state().objects).expect("an adapter").0;
        let before = (property(&adapter, ADAPTER, "Discovering"), property(&adapter, ADVERTISING_MANAGER, "ActiveInstances"));
        call("ble.scanStart", json!({})).expect("scanStart");
        thread::sleep(Duration::from_secs(6));
        call("ble.scanStop", json!({})).expect("scanStop");
        assert_eq!(property(&adapter, ADAPTER, "Discovering"), before.0, "discovery is back as it was");

        let service = VM_SERVICE;
        ok("ble.serverAddService", json!({
            "uuid": service,
            "characteristics": [{ "uuid": VM_READ, "properties": ["read"], "value": wire_of(&[1, 2, 3]) }],
        }));
        assert!(wait_for("ble.serverService", 5), "BlueZ accepted the service");
        ok("ble.advertiseStart", json!({ "serviceUuids": [service], "timeoutMs": 4000 }));
        assert!(wait_for("ble.advertise", 5), "BlueZ answered the advertisement");
        assert_eq!(property(&adapter, ADVERTISING_MANAGER, "ActiveInstances"), "y 1", "BlueZ runs our advertisement");
        thread::sleep(Duration::from_secs(6));
        assert_eq!(property(&adapter, ADVERTISING_MANAGER, "ActiveInstances"), before.1, "advertising is over");
        ok("ble.serverClear", json!({}));
        release(APP);
        thread::sleep(Duration::from_secs(1));
        assert_eq!(property(&adapter, ADAPTER, "Discovering"), before.0, "discovery is back as it was");
    }

    /// Gives BlueZ the device object of `dev` as a scan would, then leaves it disconnected.
    fn make_known(dev: &str) {
        let bus = bus().expect("BlueZ");
        let adapter = adapter_of(&state().objects).expect("an adapter").0;
        let props: HashMap<&str, Variant> = HashMap::from([
            ("Address", Variant::from(dev)),
            ("AddressType", Variant::from("public")),
        ]);
        // BlueZ reports a failed connect here even when it keeps the device, so the answer is not checked.
        let _ = bluez::<()>(&bus, &adapter, ADAPTER, "ConnectDevice", &(props,));
        let path = format!("{adapter}/dev_{}", dev.replace(':', "_"));
        assert!(wait_until(20, || state().objects.contains_key(&path)), "BlueZ knows the device");
        // A connect that BlueZ still has in hand can finish after the call above, so wait for it to settle.
        let connected = || state().objects.get(&path).and_then(|i| i.get(DEVICE)).and_then(|p| prop::<bool>(p, "Connected"));
        let until = Instant::now() + Duration::from_secs(20);
        let mut quiet_since = None;
        while Instant::now() < until {
            if connected() == Some(true) {
                let _ = bluez::<()>(&bus, &path, DEVICE, "Disconnect", &());
                quiet_since = None;
            } else if quiet_since.get_or_insert_with(Instant::now).elapsed() > Duration::from_secs(3) {
                return;
            }
            thread::sleep(Duration::from_millis(100));
        }
        panic!("the device stays connected");
    }

    /// Central on the first virtual controller, against the Python peripheral on the second. Run in the VM with
    /// `cargo test --lib vm_central -- --ignored --nocapture` after `~/ble/run-central.sh` starts the peripheral.
    #[test]
    #[ignore = "needs two virtual controllers and ~/ble/peripheral.py in the VM"]
    fn vm_central() {
        attach();
        let dev = peer();
        assert!(!dev.is_empty(), "~/ble/peer.addr is written by the peripheral");

        // btvirt's advertising reports carry no RSSI, and BlueZ makes no device object from them, so the scan cannot
        // find the peripheral here. The device object comes from BlueZ's experimental ConnectDevice instead (run with
        // bluetoothd -E); the scan itself is not proved in the VM.
        make_known(&dev);

        ok("ble.connect", json!({ "deviceId": dev }));
        assert!(wait_event("ble.connection", 5, |p| p["connected"] == json!(true)).is_some(), "connected");
        ok("ble.discover", json!({ "deviceId": dev }));
        assert!(wait_event("ble.mtu", 5, |_| true).is_some(), "discovered: MTU reported");

        let services = ok("ble.services", json!({ "deviceId": dev }));
        let svc = services["services"].as_array().and_then(|list| list.iter().find(|s| s["uuid"] == json!(VM_SERVICE)));
        let chars = svc.and_then(|s| s["characteristics"].as_array()).map(Vec::len).unwrap_or(0);
        assert_eq!(chars, 3, "the service and its three characteristics");

        let ids = |service: &str, characteristic: &str| json!({ "deviceId": dev, "service": service, "characteristic": characteristic });
        let read = ok("ble.read", ids(VM_SERVICE, VM_READ));
        assert_eq!(unwire(&read["data"]), b"hello", "read the value");

        ok("ble.write", json!({ "deviceId": dev, "service": VM_SERVICE, "characteristic": VM_WRITE, "data": wire_of(&[9]) }));
        ok("ble.write", json!({
            "deviceId": dev, "service": VM_SERVICE, "characteristic": VM_WRITE, "data": wire_of(&[8]), "writeType": "noResponse",
        }));

        let desc = ok("ble.readDescriptor", json!({ "deviceId": dev, "service": VM_SERVICE, "characteristic": VM_READ, "descriptor": "2901" }));
        assert_eq!(unwire(&desc["data"]), b"desc", "descriptor read");
        ok("ble.writeDescriptor", json!({
            "deviceId": dev, "service": VM_SERVICE, "characteristic": VM_WRITE, "descriptor": "2901", "data": wire_of(&[0x31]),
        }));
        let back = ok("ble.readDescriptor", json!({ "deviceId": dev, "service": VM_SERVICE, "characteristic": VM_WRITE, "descriptor": "2901" }));
        assert_eq!(unwire(&back["data"]), [0x31], "descriptor written and read back");

        ok("ble.notifyStart", ids(VM_SERVICE, VM_NOTIFY));
        let before = events_named("ble.characteristic");
        assert!(wait_for("ble.characteristic", 10), "notifications arrive");
        thread::sleep(Duration::from_millis(600));
        ok("ble.notifyStop", ids(VM_SERVICE, VM_NOTIFY));
        let got = events_named("ble.characteristic") - before;
        eprintln!("notifications while subscribed: {got}");
        assert!(got >= 3, "several notifications, got {got}");

        // btvirt gives no RSSI, so the honest answer here is that it is not known; a real radio gives a number.
        match call("ble.readRssi", json!({ "deviceId": dev })) {
            Ok(rssi) => assert!(rssi["rssi"].is_number(), "RSSI is a number"),
            Err(e) => assert!(e.message.contains("not known"), "{}", e.message),
        }

        ok("ble.disconnect", json!({ "deviceId": dev }));
        assert!(wait_event("ble.connection", 5, |p| p["connected"] == json!(false)).is_some(), "disconnected");

        // The link breaks on the peripheral's side: the central hears it.
        ok("ble.connect", json!({ "deviceId": dev }));
        ok("ble.discover", json!({ "deviceId": dev }));
        let drops_before = log().iter().filter(|(n, p)| n == "ble.connection" && p["connected"] == json!(false)).count();
        std::fs::write(vm_dir().join("drop"), b"").expect("the drop file");
        let dropped = wait_until(20, || {
            log().iter().filter(|(n, p)| n == "ble.connection" && p["connected"] == json!(false)).count() > drops_before
        });
        assert!(dropped, "the link ended from the other side");
        eprintln!("vm central: every step passed");
    }

    /// Peripheral on the first virtual controller, with ~/ble/client.py on the second. Run in the VM with
    /// `cargo test --lib vm_peripheral -- --ignored --nocapture`, then the client runs and ends the test.
    #[test]
    #[ignore = "needs two virtual controllers and ~/ble/client.py in the VM"]
    fn vm_peripheral() {
        attach();
        let dir = vm_dir();
        let _ = std::fs::remove_file(dir.join("client-done"));
        ok("ble.serverAddService", json!({
            "uuid": VM_SERVICE,
            "characteristics": [
                { "uuid": VM_READ, "properties": ["read"], "value": wire_of(b"hello"),
                  "descriptors": [{ "uuid": "2901", "value": wire_of(b"desc") }] },
                { "uuid": VM_WRITE, "properties": ["read", "write", "writeNoResponse"] },
                { "uuid": VM_NOTIFY, "properties": ["read", "notify"], "value": wire_of(&[0]) },
            ],
        }));
        assert!(wait_for("ble.serverService", 10), "BlueZ accepted the service");
        ok("ble.advertiseStart", json!({ "serviceUuids": [VM_SERVICE], "includeDeviceName": true }));
        assert!(wait_event("ble.advertise", 10, |p| p["started"] == json!(true)).is_some(), "advertising");
        std::fs::write(dir.join("rust-ready"), b"").expect("the ready file");

        // Answers each write with what its first byte asks: 1 accepts, 2 refuses, 3 never answers.
        let mut seen = 0;
        let mut notified = false;
        let mut writes = Vec::new();
        let until = Instant::now() + Duration::from_secs(150);
        while !dir.join("client-done").exists() && Instant::now() < until {
            let pending: Vec<Value> = {
                let log = log();
                let all: Vec<Value> = log.iter().filter(|(n, _)| n == "ble.serverWriteRequest").map(|(_, p)| p.clone()).collect();
                all.into_iter().skip(seen).collect()
            };
            for request in pending {
                seen += 1;
                let data = unwire(&request["data"]);
                let first = data.first().copied().unwrap_or(0);
                let answer = match first {
                    1 => Some(0),
                    2 => Some(0x80),
                    _ => None,
                };
                writes.push(format!("{first}:{}", request["responseNeeded"]));
                if let (Some(status), true) = (answer, request["responseNeeded"] == json!(true)) {
                    ok("ble.serverRespond", json!({ "requestId": request["requestId"], "status": status }));
                }
            }
            if !notified && dir.join("subscribed").exists() {
                notified = true;
                for n in 1..=5u8 {
                    ok("ble.serverNotify", json!({ "service": VM_SERVICE, "characteristic": VM_NOTIFY, "data": wire_of(&[n]) }));
                    thread::sleep(Duration::from_millis(200));
                }
            }
            thread::sleep(Duration::from_millis(50));
        }
        eprintln!("writes seen (first byte:responseNeeded): {writes:?}");
        assert!(dir.join("client-done").exists(), "the client finished");
        ok("ble.serverClear", json!({}));
        ok("ble.advertiseStop", json!({}));
        release(APP);
        std::fs::write(dir.join("rust-done"), b"").expect("the done file");
    }

    /// Powers the adapter off and on, then restarts bluetoothd: after each, the page adds its service and advertises
    /// again, which fails when the exports of the last round were left on our object server. Run in the VM with
    /// `cargo test --lib vm_power_cycle -- --ignored --nocapture`; the restart needs `sudo -n systemctl`.
    #[test]
    #[ignore = "needs a virtual controller in the VM and passwordless sudo for systemctl"]
    fn vm_power_cycle() {
        attach();
        // Both virtual controllers: the module uses the first powered adapter, so one off would leave the other in use.
        let adapters = ["/org/bluez/hci0", "/org/bluez/hci1"];
        let publish = |round: &str| {
            ok("ble.serverAddService", json!({
                "uuid": VM_SERVICE,
                "characteristics": [{ "uuid": VM_READ, "properties": ["read"], "value": wire_of(b"hello") }],
            }));
            ok("ble.advertiseStart", json!({ "serviceUuids": [VM_SERVICE] }));
            let started = log().iter().rev().find(|(n, _)| n == "ble.advertise").map(|(_, p)| p.clone());
            assert_eq!(started, Some(json!({ "started": true })), "{round}: advertising started");
        };
        publish("before the power cycle");

        let seen = events_named("ble.adapter");
        for adapter in adapters {
            set_powered(adapter, false);
        }
        assert!(wait_adapter(seen, false), "the adapter reported off");
        for adapter in adapters {
            set_powered(adapter, true);
        }
        assert!(wait_powered(), "the adapter is on again");
        publish("after the power cycle");

        let seen = events_named("ble.adapter");
        let restarted = Command::new("sudo").args(["-n", "systemctl", "restart", "bluetooth"]).status();
        assert!(restarted.is_ok_and(|s| s.success()), "bluetoothd restarts");
        assert!(wait_adapter(seen, false), "the adapter reported off with bluetoothd gone");
        assert!(wait_powered(), "the adapter is on after the restart");
        publish("after the bluetoothd restart");

        ok("ble.advertiseStop", json!({}));
        ok("ble.serverClear", json!({}));
        release(APP);
    }

    /// Sets the adapter's power through BlueZ, as bluetoothctl does.
    fn set_powered(adapter: &str, on: bool) {
        let value = if on { "true" } else { "false" };
        let status = Command::new("busctl")
            .args(["--system", "set-property", BLUEZ, adapter, ADAPTER, "Powered", "b", value])
            .status();
        assert!(status.is_ok_and(|s| s.success()), "BlueZ takes the power setting");
    }

    /// Whether the module says Bluetooth is on again. The page is not told then: once the adapter is off, no app holds
    /// anything, so the page asks ble.state.
    fn wait_powered() -> bool {
        wait_until(20, || {
            let state = call("ble.state", json!({}));
            state.is_ok_and(|v| v["enabled"] == json!(true))
        })
    }

    /// Whether an `ble.adapter` event with `enabled` came after the first `after` of them.
    fn wait_adapter(after: usize, enabled: bool) -> bool {
        wait_until(20, || {
            log()
                .iter()
                .filter(|(n, _)| n == "ble.adapter")
                .skip(after)
                .any(|(_, p)| p["enabled"] == json!(enabled))
        })
    }
}
