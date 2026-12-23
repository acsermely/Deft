//! ble.*: Bluetooth Low Energy through Core Bluetooth on macOS and through BlueZ on Linux, as a central and as a
//! peripheral. Differences from Android that apps see: macOS gives devices an id of its own instead of their address,
//! advertising carries only service UUIDs and the Mac's name, and there is no pairing or connection tuning to ask for.
// The helpers below are used by the macOS and Linux code only; elsewhere this module is the unsupported stub.
#![cfg_attr(not(any(target_os = "macos", target_os = "linux")), allow(dead_code))]
use super::invalid;
use crate::types::BridgeError;
#[cfg(not(target_os = "linux"))]
use super::Call;
#[cfg(not(target_os = "linux"))]
use crate::types::Outcome;
use serde_json::Value;

#[cfg(target_os = "macos")]
pub use mac::{ask_system, invoke, release};

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
pub use linux::{ask_system, invoke, release};

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
pub fn invoke(_: &Call) -> Outcome {
    Err(BridgeError::new("unsupported", "Bluetooth is not available on this platform yet"))
}
#[cfg(not(any(target_os = "macos", target_os = "linux")))]
pub fn release(_: &str) {}
#[cfg(not(any(target_os = "macos", target_os = "linux")))]
pub fn ask_system() -> Result<(), BridgeError> { Ok(()) }

const BASE: &str = "-0000-1000-8000-00805f9b34fb";

/// The full lower-case form of a UUID of 4, 8 or 36 characters.
fn uuid(raw: &str) -> Result<String, BridgeError> {
    let raw = raw.trim().to_ascii_lowercase();
    let full = match raw.len() {
        4 => format!("0000{raw}{BASE}"),
        8 => format!("{raw}{BASE}"),
        _ => raw,
    };
    let good = full.len() == 36
        && full.bytes().enumerate().all(|(i, b)| if [8, 13, 18, 23].contains(&i) { b == b'-' } else { b.is_ascii_hexdigit() });
    good.then_some(full).ok_or_else(|| invalid("a UUID has 4, 8 or 36 characters"))
}

/// The form Core Bluetooth sends in the fewest bytes. Only macOS sends that form.
#[cfg(any(target_os = "macos", test))]
fn short(full: &str) -> &str {
    full.strip_suffix(BASE).map(|s| s.strip_prefix("0000").unwrap_or(s)).unwrap_or(full)
}

const PROPERTIES: [(&str, usize); 9] = [
    ("broadcast", 0x01), ("read", 0x02), ("write", 0x08), ("writeNoResponse", 0x04), ("writeWithoutResponse", 0x04),
    ("notify", 0x10), ("indicate", 0x20), ("signed", 0x40), ("extended", 0x80),
];
const PERMISSIONS: [(&str, usize); 4] = [("read", 1), ("write", 2), ("readEncrypted", 4), ("writeEncrypted", 8)];

/// The bits of these names; `none` when there are none.
fn bits(names: Option<&Value>, known: &[(&str, usize)], none: usize) -> Result<usize, BridgeError> {
    let mut all = 0;
    for name in names.and_then(Value::as_array).into_iter().flatten() {
        let bit = known.iter().find(|k| name.as_str() == Some(k.0));
        all |= bit.ok_or_else(|| invalid(&format!("unknown characteristic property or permission {name}")))?.1;
    }
    Ok(if all == 0 { none } else { all })
}

/// What one advertisement says, for the filters.
#[derive(Default)]
struct Seen {
    id: String,
    name: String,
    services: Vec<String>,
    maker: Option<(i64, Vec<u8>)>,
}

/// One of `filters`; every field it names has to match.
#[derive(Default)]
struct Filter {
    id: Option<String>,
    name: Option<String>,
    prefix: Option<String>,
    service: Option<String>,
    maker: Option<(i64, Vec<u8>)>,
}

impl Filter {
    fn read(value: &Value) -> Result<Filter, BridgeError> {
        let text = |key: &str| value.get(key).and_then(Value::as_str).map(str::to_string);
        let args = value.as_object().ok_or_else(|| invalid("a filter is an object"))?;
        let service = value.get("services").and_then(|s| s.get(0)).and_then(Value::as_str).map(uuid).transpose()?;
        let maker = match super::int(args, "manufacturerId")? {
            Some(id) if args.contains_key("manufacturerData") => Some((id, super::bytes(args, "manufacturerData")?)),
            Some(id) => Some((id, vec![])),
            None => None,
        };
        Ok(Filter { id: text("address"), name: text("name"), prefix: text("namePrefix"), service, maker })
    }

    fn fits(&self, seen: &Seen) -> bool {
        self.id.as_ref().is_none_or(|id| id.eq_ignore_ascii_case(&seen.id))
            && self.name.as_ref().is_none_or(|n| *n == seen.name)
            && self.prefix.as_ref().is_none_or(|p| seen.name.starts_with(p))
            && self.service.as_ref().is_none_or(|s| seen.services.contains(s))
            && self.maker.as_ref().is_none_or(|(id, data)| {
                seen.maker.as_ref().is_some_and(|(have, bytes)| have == id && bytes.starts_with(data))
            })
    }
}

#[cfg(target_os = "macos")]
mod mac {
    use super::*;
    use crate::{events, modules::{bytes, int, text, wire}};
    use dispatch2::{DispatchQueue, DispatchRetained};
    use objc2::{define_class, msg_send, rc::Retained, runtime::{AnyObject, NSObject, ProtocolObject}, AnyThread, Message};
    use objc2_core_bluetooth::*;
    use objc2_foundation::*;
    use serde_json::{json, Map};
    use std::{
        collections::{HashMap, HashSet, VecDeque},
        sync::{atomic::{AtomicU64, Ordering}, mpsc, LazyLock, Mutex},
        thread,
        time::{Duration, Instant},
    };

    type Answer = Result<Value, BridgeError>;

    struct Peer {
        peripheral: Retained<CBPeripheral>,
        /// The app that connected it.
        app: Option<String>,
        connected: bool,
        /// Answers `discover` still waits for.
        discovering: usize,
    }

    struct Scan {
        app: String,
        filters: Vec<Filter>,
    }

    struct Service {
        service: Retained<CBMutableService>,
        characteristics: HashMap<String, Retained<CBMutableCharacteristic>>,
    }

    #[derive(Default)]
    struct State {
        listener: Option<Retained<Listener>>,
        central: Option<Retained<CBCentralManager>>,
        server: Option<Retained<CBPeripheralManager>>,
        peers: HashMap<String, Peer>,
        scan: Option<Scan>,
        waits: HashMap<String, VecDeque<(u64, mpsc::Sender<Answer>)>>,
        /// The app that advertises or has services.
        host: Option<String>,
        services: HashMap<String, Service>,
        /// By service and characteristic: what a read gets.
        values: HashMap<(String, String), Vec<u8>>,
        /// Centrals that used the services, and what they are subscribed to.
        centrals: HashMap<String, (Retained<CBCentral>, HashSet<(String, String)>)>,
        requests: VecDeque<(String, Retained<CBATTRequest>)>,
    }

    // Core Bluetooth objects are only touched on QUEUE, by one block at a time.
    struct OnQueue(State);
    unsafe impl Send for OnQueue {}

    static STATE: LazyLock<Mutex<OnQueue>> = LazyLock::new(|| Mutex::new(OnQueue(State::default())));
    static QUEUE: LazyLock<DispatchRetained<DispatchQueue>> = LazyLock::new(|| DispatchQueue::new("app.barebone.ble", None));
    static NEXT: AtomicU64 = AtomicU64::new(1);

    /// For the delegate, which already runs on the queue.
    fn state<R>(job: impl FnOnce(&mut State) -> R) -> R {
        job(&mut STATE.lock().unwrap_or_else(|e| e.into_inner()).0)
    }

    fn on_queue<R: Send>(job: impl FnOnce(&mut State) -> R + Send) -> R {
        let mut out = None;
        QUEUE.exec_sync(|| out = Some(state(job)));
        out.expect("the block ran")
    }

    fn failed(message: impl Into<String>) -> BridgeError {
        BridgeError::new("failed", message)
    }

    fn unknown(what: &str) -> BridgeError {
        failed(format!("no such {what}: discover the device first"))
    }

    impl State {
        fn answer(&mut self, key: &str, answer: Answer) -> bool {
            let first = self.waits.get_mut(key).and_then(VecDeque::pop_front);
            first.is_some_and(|(_, to)| to.send(answer).is_ok())
        }

        /// The connected device of an app.
        fn peer(&mut self, app: &str, id: &str) -> Result<&mut Peer, BridgeError> {
            match self.peers.get_mut(id).filter(|p| p.connected) {
                Some(peer) if peer.app.as_deref() == Some(app) => Ok(peer),
                Some(_) => Err(BridgeError::new("in_use", "Another app is connected to this device")),
                None => Err(failed("not connected")),
            }
        }

        fn characteristic(&mut self, at: &At) -> Result<(Retained<CBPeripheral>, Retained<CBCharacteristic>), BridgeError> {
            let peripheral = self.peer(&at.app, &at.device)?.peripheral.clone();
            let services = unsafe { peripheral.services() };
            let service = services.iter().flat_map(|s| s.iter()).find(|s| id_of(unsafe { s.UUID() }) == at.service);
            let all = service.ok_or_else(|| unknown("service")).map(|s| unsafe { s.characteristics() })?;
            let found = all.iter().flat_map(|c| c.iter()).find(|c| id_of(unsafe { c.UUID() }) == at.characteristic);
            Ok((peripheral, found.ok_or_else(|| unknown("characteristic"))?))
        }

        /// Emits to the app that hosts the services.
        fn tell_host(&self, event: &str, payload: Value) {
            if let Some(app) = &self.host {
                events::emit(app, event, payload);
            }
        }

        /// Core Bluetooth does not report connections to the Mac's services: a central counts as connected from its
        /// first request until its last subscription ends.
        fn meet(&mut self, central: &CBCentral) -> String {
            let id = unsafe { central.identifier() }.UUIDString().to_string();
            if !self.centrals.contains_key(&id) {
                self.centrals.insert(id.clone(), (central.retain(), HashSet::new()));
                self.tell_host("ble.serverConnection", json!({ "deviceId": id, "connected": true, "status": 0 }));
                let mtu = unsafe { central.maximumUpdateValueLength() } + 3;
                self.tell_host("ble.serverMtu", json!({ "deviceId": id, "mtu": mtu }));
            }
            id
        }

        fn discovered(&mut self, peripheral: &CBPeripheral, more: usize) {
            let id = peer_id(peripheral);
            let Some(peer) = self.peers.get_mut(&id) else { return };
            peer.discovering = (peer.discovering + more).saturating_sub(1);
            if peer.discovering == 0 {
                self.answer(&format!("discover {id}"), Ok(Value::Null));
            }
        }

        fn close_server(&mut self) {
            if let Some(server) = &self.server {
                unsafe {
                    server.stopAdvertising();
                    server.removeAllServices();
                }
            }
            self.services.clear();
            self.values.clear();
            self.centrals.clear();
            self.requests.clear();
            self.host = None;
        }
    }

    fn id_of(id: Retained<CBUUID>) -> String {
        uuid(&unsafe { id.UUIDString() }.to_string()).unwrap_or_default()
    }

    fn cb_uuid(full: &str) -> Retained<CBUUID> {
        unsafe { CBUUID::UUIDWithString(&NSString::from_str(short(full))) }
    }

    fn peer_id(peripheral: &CBPeripheral) -> String {
        unsafe { peripheral.identifier() }.UUIDString().to_string()
    }

    fn message(error: Option<&NSError>) -> Result<(), BridgeError> {
        error.map_or(Ok(()), |e| Err(failed(e.localizedDescription().to_string())))
    }

    /// Service and characteristic of a characteristic.
    fn place(c: &CBCharacteristic) -> (String, String) {
        let service = unsafe { c.service() }.map(|s| id_of(unsafe { s.UUID() })).unwrap_or_default();
        (service, id_of(unsafe { c.UUID() }))
    }

    fn key(what: &str, peripheral: &CBPeripheral, c: &CBCharacteristic) -> String {
        let (service, characteristic) = place(c);
        format!("{what} {} {service} {characteristic}", peer_id(peripheral))
    }

    fn descriptor_key(what: &str, peripheral: &CBPeripheral, d: &CBDescriptor) -> Option<String> {
        let c = unsafe { d.characteristic() }?;
        Some(format!("{} {}", key(what, peripheral, &c), id_of(unsafe { d.UUID() })))
    }

    define_class!(
        #[unsafe(super(NSObject))]
        struct Listener;

        unsafe impl NSObjectProtocol for Listener {}

        unsafe impl CBCentralManagerDelegate for Listener {
            #[unsafe(method(centralManagerDidUpdateState:))]
            fn central_state(&self, central: &CBCentralManager) {
                let on = unsafe { central.state() } == CBManagerState::PoweredOn;
                state(|s| {
                    let mut apps: HashSet<String> = s.peers.values().filter_map(|p| p.app.clone()).collect();
                    apps.extend(s.scan.as_ref().map(|scan| scan.app.clone()));
                    apps.extend(s.host.clone());
                    if !on {
                        s.scan = None;
                        s.peers.clear();
                    }
                    apps.iter().for_each(|app| events::emit(app, "ble.adapter", json!({ "enabled": on })));
                });
            }

            #[unsafe(method(centralManager:didDiscoverPeripheral:advertisementData:RSSI:))]
            fn found(
                &self,
                _: &CBCentralManager,
                peripheral: &CBPeripheral,
                data: &NSDictionary<NSString, AnyObject>,
                rssi: &NSNumber,
            ) {
                let (seen, payload) = unsafe { advertisement(peripheral, data, rssi) };
                state(|s| {
                    let Some(scan) = &s.scan else { return };
                    if !scan.filters.is_empty() && !scan.filters.iter().any(|f| f.fits(&seen)) {
                        return;
                    }
                    events::emit(&scan.app, "ble.scanResult", payload);
                    // Core Bluetooth forgets a device nobody holds.
                    s.peers.entry(seen.id).or_insert_with(|| Peer {
                        peripheral: peripheral.retain(), app: None, connected: false, discovering: 0,
                    });
                });
            }

            #[unsafe(method(centralManager:didConnectPeripheral:))]
            fn connected(&self, _: &CBCentralManager, peripheral: &CBPeripheral) {
                let id = peer_id(peripheral);
                state(|s| {
                    let Some(peer) = s.peers.get_mut(&id) else { return };
                    peer.connected = true;
                    if let Some(app) = &peer.app {
                        events::emit(app, "ble.connection", json!({ "deviceId": id, "connected": true, "status": 0 }));
                    }
                    s.answer(&format!("connect {id}"), Ok(Value::Null));
                });
            }

            #[unsafe(method(centralManager:didFailToConnectPeripheral:error:))]
            fn not_connected(&self, _: &CBCentralManager, peripheral: &CBPeripheral, error: Option<&NSError>) {
                gone(peripheral, error);
            }

            #[unsafe(method(centralManager:didDisconnectPeripheral:error:))]
            fn disconnected(&self, _: &CBCentralManager, peripheral: &CBPeripheral, error: Option<&NSError>) {
                gone(peripheral, error);
            }
        }

        unsafe impl CBPeripheralDelegate for Listener {
            #[unsafe(method(peripheral:didDiscoverServices:))]
            fn services(&self, peripheral: &CBPeripheral, _: Option<&NSError>) {
                let services = unsafe { peripheral.services() };
                let mut more = 0;
                for service in services.iter().flat_map(|s| s.iter()) {
                    unsafe {
                        peripheral.discoverIncludedServices_forService(None, &service);
                        peripheral.discoverCharacteristics_forService(None, &service);
                    }
                    more += 2;
                }
                state(|s| s.discovered(peripheral, more));
            }

            #[unsafe(method(peripheral:didDiscoverIncludedServicesForService:error:))]
            fn included(&self, peripheral: &CBPeripheral, _: &CBService, _: Option<&NSError>) {
                state(|s| s.discovered(peripheral, 0));
            }

            #[unsafe(method(peripheral:didDiscoverCharacteristicsForService:error:))]
            fn characteristics(&self, peripheral: &CBPeripheral, service: &CBService, _: Option<&NSError>) {
                let all = unsafe { service.characteristics() };
                let mut more = 0;
                for c in all.iter().flat_map(|c| c.iter()) {
                    unsafe { peripheral.discoverDescriptorsForCharacteristic(&c) };
                    more += 1;
                }
                state(|s| s.discovered(peripheral, more));
            }

            #[unsafe(method(peripheral:didDiscoverDescriptorsForCharacteristic:error:))]
            fn descriptors(&self, peripheral: &CBPeripheral, _: &CBCharacteristic, _: Option<&NSError>) {
                state(|s| s.discovered(peripheral, 0));
            }

            /// Both the answer to a read and a notification.
            #[unsafe(method(peripheral:didUpdateValueForCharacteristic:error:))]
            fn value(&self, peripheral: &CBPeripheral, c: &CBCharacteristic, error: Option<&NSError>) {
                let data = wire(&unsafe { c.value() }.map(|v| v.to_vec()).unwrap_or_default());
                let answer = message(error).map(|_| json!({ "data": data }));
                state(|s| {
                    if s.answer(&key("read", peripheral, c), answer) || error.is_some() {
                        return;
                    }
                    let id = peer_id(peripheral);
                    if let Some(app) = s.peers.get(&id).and_then(|p| p.app.as_ref()) {
                        let (service, characteristic) = place(c);
                        let payload = json!({ "deviceId": id, "service": service, "characteristic": characteristic, "data": data });
                        events::emit(app, "ble.characteristic", payload);
                    }
                });
            }

            #[unsafe(method(peripheral:didWriteValueForCharacteristic:error:))]
            fn written(&self, peripheral: &CBPeripheral, c: &CBCharacteristic, error: Option<&NSError>) {
                state(|s| s.answer(&key("write", peripheral, c), message(error).map(|_| Value::Null)));
            }

            #[unsafe(method(peripheral:didUpdateNotificationStateForCharacteristic:error:))]
            fn notifying(&self, peripheral: &CBPeripheral, c: &CBCharacteristic, error: Option<&NSError>) {
                state(|s| s.answer(&key("notify", peripheral, c), message(error).map(|_| Value::Null)));
            }

            #[unsafe(method(peripheral:didUpdateValueForDescriptor:error:))]
            fn descriptor(&self, peripheral: &CBPeripheral, d: &CBDescriptor, error: Option<&NSError>) {
                let answer = message(error).map(|_| json!({ "data": wire(&descriptor_bytes(d)) }));
                if let Some(key) = descriptor_key("read", peripheral, d) {
                    state(|s| s.answer(&key, answer));
                }
            }

            #[unsafe(method(peripheral:didWriteValueForDescriptor:error:))]
            fn descriptor_written(&self, peripheral: &CBPeripheral, d: &CBDescriptor, error: Option<&NSError>) {
                if let Some(key) = descriptor_key("write", peripheral, d) {
                    state(|s| s.answer(&key, message(error).map(|_| Value::Null)));
                }
            }

            #[unsafe(method(peripheral:didReadRSSI:error:))]
            fn rssi(&self, peripheral: &CBPeripheral, rssi: &NSNumber, error: Option<&NSError>) {
                let answer = message(error).map(|_| json!({ "rssi": rssi.integerValue() }));
                state(|s| s.answer(&format!("rssi {}", peer_id(peripheral)), answer));
            }
        }

        unsafe impl CBPeripheralManagerDelegate for Listener {
            #[unsafe(method(peripheralManagerDidUpdateState:))]
            fn server_state(&self, _: &CBPeripheralManager) {}

            #[unsafe(method(peripheralManagerDidStartAdvertising:error:))]
            fn advertising(&self, _: &CBPeripheralManager, error: Option<&NSError>) {
                let payload = match error {
                    Some(e) => json!({ "started": false, "error": e.code() }),
                    None => json!({ "started": true }),
                };
                state(|s| s.tell_host("ble.advertise", payload));
            }

            #[unsafe(method(peripheralManager:didAddService:error:))]
            fn added(&self, _: &CBPeripheralManager, service: &CBService, error: Option<&NSError>) {
                let id = id_of(unsafe { service.UUID() });
                state(|s| {
                    let status = error.map_or(0, |e| e.code());
                    s.tell_host("ble.serverService", json!({ "uuid": id, "status": status, "ok": error.is_none() }));
                    if error.is_some() {
                        s.services.remove(&id);
                    }
                    s.answer(&format!("add {id}"), message(error).map(|_| Value::Null));
                });
            }

            #[unsafe(method(peripheralManager:central:didSubscribeToCharacteristic:))]
            fn subscribed(&self, _: &CBPeripheralManager, central: &CBCentral, c: &CBCharacteristic) {
                state(|s| {
                    let id = s.meet(central);
                    let at = place(c);
                    let indicate = unsafe { c.properties() }.contains(CBCharacteristicProperties::Indicate);
                    let mode = if indicate { "indicate" } else { "notify" };
                    s.tell_host("ble.serverSubscription", json!({
                        "deviceId": id, "service": at.0, "characteristic": at.1, "subscribed": true, "mode": mode,
                    }));
                    if let Some(central) = s.centrals.get_mut(&id) {
                        central.1.insert(at);
                    }
                });
            }

            #[unsafe(method(peripheralManager:central:didUnsubscribeFromCharacteristic:))]
            fn unsubscribed(&self, _: &CBPeripheralManager, central: &CBCentral, c: &CBCharacteristic) {
                state(|s| {
                    let id = s.meet(central);
                    let at = place(c);
                    s.tell_host("ble.serverSubscription", json!({
                        "deviceId": id, "service": at.0, "characteristic": at.1, "subscribed": false,
                    }));
                    let left = s.centrals.get_mut(&id).map(|central| {
                        central.1.remove(&at);
                        central.1.len()
                    });
                    if left == Some(0) {
                        s.centrals.remove(&id);
                        s.tell_host("ble.serverConnection", json!({ "deviceId": id, "connected": false, "status": 0 }));
                    }
                });
            }

            #[unsafe(method(peripheralManager:didReceiveReadRequest:))]
            fn read(&self, server: &CBPeripheralManager, request: &CBATTRequest) {
                state(|s| unsafe {
                    let id = s.meet(&request.central());
                    let at = place(&request.characteristic());
                    let offset = request.offset();
                    let value = s.values.get(&at).cloned().unwrap_or_default();
                    match value.get(offset..) {
                        Some(rest) => {
                            request.setValue(Some(&NSData::with_bytes(rest)));
                            server.respondToRequest_withResult(request, CBATTError::Success);
                        }
                        None => server.respondToRequest_withResult(request, CBATTError::InvalidOffset),
                    }
                    s.tell_host("ble.serverReadRequest", json!({
                        "deviceId": id, "service": at.0, "characteristic": at.1, "offset": offset, "auto": true,
                    }));
                });
            }

            #[unsafe(method(peripheralManager:didReceiveWriteRequests:))]
            fn writes(&self, server: &CBPeripheralManager, requests: &NSArray<CBATTRequest>) {
                state(|s| {
                    for (i, request) in requests.iter().enumerate() {
                        let (central, c) = unsafe { (request.central(), request.characteristic()) };
                        let id = s.meet(&central);
                        let at = place(&c);
                        let data = unsafe { request.value() }.map(|v| v.to_vec()).unwrap_or_default();
                        let offset = unsafe { request.offset() };
                        let value = s.values.entry(at.clone()).or_default();
                        value.truncate(offset);
                        value.extend(&data);
                        // One answer, to the first request, is for all of them. Core Bluetooth does not say whether the
                        // central waits for it, so the page is asked whenever it could.
                        let waits = i == 0 && unsafe { c.properties() }.contains(CBCharacteristicProperties::Write);
                        let request_id = format!("{id}:{}", NEXT.fetch_add(1, Ordering::Relaxed));
                        s.tell_host("ble.serverWriteRequest", json!({
                            "requestId": request_id, "deviceId": id, "service": at.0, "characteristic": at.1,
                            "offset": offset, "data": wire(&data), "prepared": false, "responseNeeded": waits,
                        }));
                        if waits {
                            s.requests.push_back((request_id, request));
                            if s.requests.len() > 64 {
                                s.requests.pop_front();
                            }
                        } else if i == 0 {
                            unsafe { server.respondToRequest_withResult(&request, CBATTError::Success) };
                        }
                    }
                });
            }
        }
    );

    fn gone(peripheral: &CBPeripheral, error: Option<&NSError>) {
        let id = peer_id(peripheral);
        state(|s| {
            let Some(peer) = s.peers.get_mut(&id) else { return };
            peer.connected = false;
            peer.discovering = 0;
            if let Some(app) = peer.app.take() {
                let status = error.map_or(0, |e| e.code());
                events::emit(&app, "ble.connection", json!({ "deviceId": id, "connected": false, "status": status }));
            }
            // Dropping the senders ends every call that waits for this device.
            let own = |key: &str| key.split(' ').nth(1) == Some(&id);
            s.waits.retain(|key, _| !own(key));
        });
    }

    fn descriptor_bytes(d: &CBDescriptor) -> Vec<u8> {
        let Some(value) = (unsafe { d.value() }) else { return vec![] };
        match value.downcast::<NSData>() {
            Ok(data) => data.to_vec(),
            Err(value) => match value.downcast::<NSString>() {
                Ok(text) => text.to_string().into_bytes(),
                Err(value) => value
                    .downcast::<NSNumber>()
                    .map(|n| n.unsignedShortValue().to_le_bytes().to_vec())
                    .unwrap_or_default(),
            },
        }
    }

    unsafe fn advertisement(
        peripheral: &CBPeripheral,
        data: &NSDictionary<NSString, AnyObject>,
        rssi: &NSNumber,
    ) -> (Seen, Value) {
        let get = |key: &NSString| data.objectForKey(key);
        let name = get(CBAdvertisementDataLocalNameKey).and_then(|n| n.downcast::<NSString>().ok()).or_else(|| peripheral.name());
        let number = |key: &NSString| get(key).and_then(|n| n.downcast::<NSNumber>().ok());
        let services = get(CBAdvertisementDataServiceUUIDsKey).and_then(|s| s.downcast::<NSArray>().ok());
        let services: Vec<String> = services
            .iter()
            .flat_map(|s| s.iter())
            .filter_map(|u| u.downcast::<CBUUID>().ok().map(id_of))
            .collect();
        let mut service_data = Map::new();
        if let Some(all) = get(CBAdvertisementDataServiceDataKey).and_then(|s| s.downcast::<NSDictionary>().ok()) {
            let (ids, values) = all.to_vecs();
            for (id, value) in ids.into_iter().zip(values) {
                if let (Ok(id), Ok(value)) = (id.downcast::<CBUUID>(), value.downcast::<NSData>()) {
                    service_data.insert(id_of(id), wire(&value.to_vec()));
                }
            }
        }
        let maker = get(CBAdvertisementDataManufacturerDataKey).and_then(|m| m.downcast::<NSData>().ok()).map(|m| m.to_vec());
        let maker = maker.filter(|m| m.len() >= 2).map(|m| (u16::from_le_bytes([m[0], m[1]]) as i64, m[2..].to_vec()));
        let id = peer_id(peripheral);
        let name = name.map(|n| n.to_string()).unwrap_or_default();
        let made: Map<String, Value> = maker.iter().map(|(id, data)| (id.to_string(), wire(data))).collect();
        let mut payload = json!({
            "deviceId": id,
            "address": id,
            "name": name,
            "rssi": rssi.integerValue(),
            "isConnectable": number(CBAdvertisementDataIsConnectable).is_some_and(|n| n.boolValue()),
            "serviceUuids": services,
            "serviceData": service_data,
            "manufacturerData": made,
        });
        if let Some(power) = number(CBAdvertisementDataTxPowerLevelKey) {
            payload["txPower"] = json!(power.integerValue());
        }
        (Seen { id, name, services, maker }, payload)
    }

    // ---- calls ----

    pub fn ask_system() -> Result<(), BridgeError> {
        power().map(|_| ())
    }

    /// Starts Core Bluetooth, which is when macOS asks the user, and waits until it knows whether it may and is on.
    fn power() -> Result<bool, BridgeError> {
        // macOS stops a process that uses Bluetooth without saying why in its Info.plist.
        if NSBundle::mainBundle().bundleIdentifier().is_none() {
            return Err(BridgeError::new("unavailable", "Bluetooth needs the Barebone app bundle"));
        }
        let until = Instant::now() + Duration::from_secs(120);
        loop {
            let now = on_queue(|s| unsafe {
                let listener = s.listener.get_or_insert_with(|| msg_send![Listener::alloc(), init]);
                let central = s.central.get_or_insert_with(|| {
                    let delegate = ProtocolObject::from_ref(&**listener);
                    CBCentralManager::initWithDelegate_queue(CBCentralManager::alloc(), Some(delegate), Some(&QUEUE))
                });
                central.state()
            });
            match now {
                CBManagerState::PoweredOn => return Ok(true),
                CBManagerState::PoweredOff => return Ok(false),
                CBManagerState::Unauthorized => {
                    let how = "Allow this app in System Settings, Privacy & Security, Bluetooth";
                    return Err(BridgeError::new("os_permission_missing", how));
                }
                CBManagerState::Unsupported => return Err(BridgeError::new("unavailable", "This Mac has no Bluetooth")),
                _ if Instant::now() > until => return Err(BridgeError::new("unavailable", "Bluetooth did not start")),
                _ => thread::sleep(Duration::from_millis(50)),
            }
        }
    }

    fn need_power() -> Result<(), BridgeError> {
        if power()? { Ok(()) } else { Err(BridgeError::new("unavailable", "Bluetooth is off")) }
    }

    /// Starts something on the queue and waits for the delegate to hear the answer to `key`.
    fn ask(key: &str, seconds: u64, start: impl FnOnce(&mut State) -> Result<(), BridgeError> + Send) -> Outcome {
        let (to, answer) = mpsc::channel();
        let turn = NEXT.fetch_add(1, Ordering::Relaxed);
        on_queue(|s| {
            s.waits.entry(key.into()).or_default().push_back((turn, to));
            start(s).inspect_err(|_| forget(s, key, turn))
        })?;
        match answer.recv_timeout(Duration::from_secs(seconds)) {
            Ok(answer) => answer,
            Err(mpsc::RecvTimeoutError::Disconnected) => Err(failed("the device disconnected")),
            Err(mpsc::RecvTimeoutError::Timeout) => {
                on_queue(|s| forget(s, key, turn));
                Err(failed("the device did not answer in time"))
            }
        }
    }

    fn forget(s: &mut State, key: &str, turn: u64) {
        if let Some(waits) = s.waits.get_mut(key) {
            waits.retain(|w| w.0 != turn);
        }
    }

    /// A characteristic of a device, as a call names it.
    struct At {
        app: String,
        device: String,
        service: String,
        characteristic: String,
    }

    impl At {
        fn of(call: &Call) -> Result<At, BridgeError> {
            Ok(At {
                app: call.app.id.clone(),
                device: device(call)?,
                service: uuid(text(call.args, "service")?)?,
                characteristic: uuid(text(call.args, "characteristic")?)?,
            })
        }

        fn key(&self, what: &str) -> String {
            format!("{what} {} {} {}", self.device, self.service, self.characteristic)
        }
    }

    fn device(call: &Call) -> Result<String, BridgeError> {
        Ok(text(call.args, "deviceId")?.to_ascii_uppercase())
    }

    pub fn invoke(call: &Call) -> Outcome {
        let app = call.app.id.as_str();
        if call.method == "ble.state" {
            let on = power()?;
            let own = on_queue(|s| s.host.as_deref() == Some(app) || s.scan.as_ref().is_some_and(|scan| scan.app == app));
            let mut out = json!({
                "available": true, "enabled": on, "emulator": false, "leSupported": true, "advertisingSupported": true,
                "offloadedFiltering": false, "offloadedScanBatching": false, "multipleAdvertisement": false,
            });
            if own {
                out["radioOwner"] = json!(true);
            }
            return Ok(out);
        }
        need_power()?;
        match call.method {
            "ble.scanStart" => scan(call),
            "ble.scanStop" => {
                on_queue(|s| stop_scan(s, app));
                Ok(Value::Null)
            }
            "ble.connect" => connect(app, &device(call)?),
            "ble.disconnect" => {
                let id = device(call)?;
                on_queue(|s| {
                    let peripheral = s.peer(app, &id)?.peripheral.clone();
                    if let Some(central) = &s.central {
                        unsafe { central.cancelPeripheralConnection(&peripheral) };
                    }
                    Ok(Value::Null)
                })
            }
            "ble.discover" => discover(app, &device(call)?),
            "ble.services" => {
                let id = device(call)?;
                on_queue(|s| Ok(json!({ "services": unsafe { services(&s.peer(app, &id)?.peripheral) } })))
            }
            "ble.read" => {
                let at = At::of(call)?;
                ask(&at.key("read"), 10, |s| {
                    let (peripheral, c) = s.characteristic(&at)?;
                    unsafe { peripheral.readValueForCharacteristic(&c) };
                    Ok(())
                })
            }
            "ble.write" => write(call),
            "ble.readDescriptor" | "ble.writeDescriptor" => descriptor(call),
            "ble.notifyStart" | "ble.notifyStop" => notify(&At::of(call)?, call.method == "ble.notifyStart"),
            "ble.readRssi" => {
                let id = device(call)?;
                ask(&format!("rssi {id}"), 10, |s| {
                    unsafe { s.peer(app, &id)?.peripheral.readRSSI() };
                    Ok(())
                })
            }
            "ble.advertiseStart" | "ble.serverAddService" => {
                host(app)?;
                if call.method == "ble.advertiseStart" { advertise(call) } else { add_service(call) }
            }
            "ble.advertiseStop" => {
                on_queue(|s| if s.host.as_deref() == Some(app) { stop_advertising(s) });
                Ok(Value::Null)
            }
            "ble.serverRemoveService" | "ble.serverClear" => {
                let one = match call.method {
                    "ble.serverClear" => None,
                    _ => Some(uuid(text(call.args, "uuid")?)?),
                };
                on_queue(|s| {
                    if s.host.as_deref() != Some(app) {
                        return Ok(Value::Null);
                    }
                    let these: Vec<String> = s.services.keys().filter(|k| one.as_ref().is_none_or(|o| o == *k)).cloned().collect();
                    if one.is_some() && these.is_empty() {
                        return Err(failed("no such service"));
                    }
                    for id in these {
                        if let (Some(service), Some(server)) = (s.services.remove(&id), &s.server) {
                            unsafe { server.removeService(&service.service) };
                        }
                        s.values.retain(|at, _| at.0 != id);
                    }
                    Ok(Value::Null)
                })
            }
            "ble.serverNotify" => server_notify(call),
            "ble.serverRespond" => {
                let id = text(call.args, "requestId")?;
                let status = int(call.args, "status")?.unwrap_or(0);
                on_queue(|s| {
                    let found = s.requests.iter().position(|r| r.0 == id).filter(|_| s.host.as_deref() == Some(app));
                    let (_, request) = found.and_then(|i| s.requests.remove(i)).ok_or_else(|| failed("unknown requestId"))?;
                    if let Some(server) = &s.server {
                        unsafe { server.respondToRequest_withResult(&request, CBATTError(status as isize)) };
                    }
                    Ok(Value::Null)
                })
            }
            _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
        }
    }

    pub fn release(app: &str) {
        let app = app.to_string();
        // Also called on the main thread, so it does not wait.
        QUEUE.exec_async(move || {
            state(|s| {
                stop_scan(s, &app);
                for peer in s.peers.values_mut().filter(|p| p.app.as_ref() == Some(&app)) {
                    peer.app = None;
                    if let Some(central) = &s.central {
                        unsafe { central.cancelPeripheralConnection(&peer.peripheral) };
                    }
                }
                if s.host.as_ref() == Some(&app) {
                    s.close_server();
                }
            });
        });
    }

    fn uuids(ids: &[String]) -> Retained<NSArray<CBUUID>> {
        NSArray::from_retained_slice(&ids.iter().map(|id| cb_uuid(id)).collect::<Vec<_>>())
    }

    fn uuid_list(value: Option<&Value>) -> Result<Vec<String>, BridgeError> {
        let all = value.and_then(Value::as_array).into_iter().flatten();
        all.map(|u| uuid(u.as_str().unwrap_or(""))).collect()
    }

    fn scan(call: &Call) -> Outcome {
        let mut filters: Vec<Filter> = Vec::new();
        for filter in call.args.get("filters").and_then(Value::as_array).into_iter().flatten() {
            filters.push(Filter::read(filter)?);
        }
        for service in uuid_list(call.args.get("serviceUuids"))? {
            filters.push(Filter { service: Some(service), ..Filter::default() });
        }
        let once = call.args.get("options").and_then(|o| o.get("callbackType")) == Some(&json!("first"));
        // macOS finds more, and spends less, when it knows the services.
        let services: Option<Vec<String>> = filters.iter().map(|f| f.service.clone()).collect();
        let services = services.filter(|s| !s.is_empty());
        let app = call.app.id.clone();
        on_queue(move |s| {
            if s.scan.as_ref().is_some_and(|scan| scan.app != app) {
                return Err(BridgeError::new("in_use", "Another app is scanning"));
            }
            // Devices change their id every few minutes, so the ones nobody connected would pile up.
            if s.peers.len() > 500 {
                s.peers.retain(|_, p| p.app.is_some());
            }
            s.scan = Some(Scan { app, filters });
            let services = services.map(|ids| uuids(&ids));
            let again = NSNumber::new_bool(!once);
            unsafe {
                let options = NSDictionary::<NSString, AnyObject>::from_slices(
                    &[CBCentralManagerScanOptionAllowDuplicatesKey], &[&**again],
                );
                if let Some(central) = &s.central {
                    central.scanForPeripheralsWithServices_options(services.as_deref(), Some(&options));
                }
            }
            Ok(Value::Null)
        })
    }

    fn stop_scan(s: &mut State, app: &str) {
        if s.scan.take_if(|scan| scan.app == app).is_some() {
            if let Some(central) = &s.central {
                unsafe { central.stopScan() };
            }
        }
    }

    fn connect(app: &str, id: &str) -> Outcome {
        let known = NSUUID::from_string(&NSString::from_str(id)).is_some();
        if !known {
            return Err(invalid("deviceId must be one that ble.scanResult gave"));
        }
        let already = on_queue(|s| s.peers.get(id).is_some_and(|p| p.connected && p.app.as_deref() == Some(app)));
        if already {
            return Ok(Value::Null);
        }
        let done = ask(&format!("connect {id}"), 20, |s| {
            let (Some(central), Some(listener)) = (s.central.clone(), s.listener.clone()) else { return Err(failed("no Bluetooth")) };
            if !s.peers.contains_key(id) {
                // Found in an earlier run of the app.
                let ids = NSUUID::from_string(&NSString::from_str(id)).map(|u| NSArray::from_retained_slice(&[u]));
                let found = ids.and_then(|ids| unsafe { central.retrievePeripheralsWithIdentifiers(&ids) }.firstObject());
                let peripheral = found.ok_or_else(|| failed("unknown device: scan for it first"))?;
                s.peers.insert(id.into(), Peer { peripheral, app: None, connected: false, discovering: 0 });
            }
            let Some(peer) = s.peers.get_mut(id) else { return Err(failed("unknown device")) };
            if peer.app.as_deref().is_some_and(|other| other != app) {
                return Err(BridgeError::new("in_use", "Another app is connected to this device"));
            }
            peer.app = Some(app.into());
            unsafe {
                peer.peripheral.setDelegate(Some(ProtocolObject::from_ref(&*listener)));
                central.connectPeripheral_options(&peer.peripheral, None);
            }
            Ok(())
        });
        if done.is_err() {
            // Core Bluetooth would try forever.
            let connected = on_queue(|s| {
                if let Some(peer) = s.peers.get_mut(id).filter(|p| !p.connected && p.app.as_deref() == Some(app)) {
                    peer.app = None;
                    if let Some(central) = &s.central {
                        unsafe { central.cancelPeripheralConnection(&peer.peripheral) };
                    }
                }
                s.peers.get(id).is_some_and(|p| p.connected && p.app.as_deref() == Some(app))
            });
            // Another call of the same app took the answer.
            if connected {
                return Ok(Value::Null);
            }
        }
        done
    }

    fn discover(app: &str, id: &str) -> Outcome {
        ask(&format!("discover {id}"), 15, |s| {
            let peer = s.peer(app, id)?;
            if peer.discovering > 0 {
                return Err(BridgeError::new("in_use", "Already discovering"));
            }
            peer.discovering = 1;
            unsafe { peer.peripheral.discoverServices(None) };
            Ok(())
        })
        .inspect_err(|e| {
            if e.code != "in_use" {
                on_queue(|s| if let Some(peer) = s.peers.get_mut(id) { peer.discovering = 0 });
            }
        })?;
        on_queue(|s| {
            let peripheral = &s.peer(app, id)?.peripheral;
            let most = unsafe { peripheral.maximumWriteValueLengthForType(CBCharacteristicWriteType::WithoutResponse) };
            events::emit(app, "ble.mtu", json!({ "deviceId": id, "mtu": most + 3 }));
            Ok(Value::Null)
        })
    }

    unsafe fn services(peripheral: &CBPeripheral) -> Vec<Value> {
        let mut number = 0;
        let all = peripheral.services();
        let mut out = Vec::new();
        for service in all.iter().flat_map(|s| s.iter()) {
            let mut characteristics = Vec::new();
            for c in service.characteristics().iter().flat_map(|c| c.iter()) {
                number += 1;
                let descriptors = c.descriptors();
                let descriptors: Vec<String> = descriptors.iter().flat_map(|d| d.iter()).map(|d| id_of(d.UUID())).collect();
                // The property bits are Bluetooth's own, the same as on Android.
                characteristics.push(json!({
                    "uuid": id_of(c.UUID()), "instanceId": number, "properties": c.properties().bits() & 0xff,
                    "permissions": 0, "descriptors": descriptors,
                }));
            }
            let included = service.includedServices();
            let included: Vec<String> = included.iter().flat_map(|i| i.iter()).map(|i| id_of(i.UUID())).collect();
            out.push(json!({
                "uuid": id_of(service.UUID()), "type": if service.isPrimary() { "primary" } else { "secondary" },
                "included": included, "characteristics": characteristics,
            }));
        }
        out
    }

    fn write(call: &Call) -> Outcome {
        let at = At::of(call)?;
        let data = bytes(call.args, "data")?;
        match call.args.get("writeType").and_then(Value::as_str) {
            Some("signed") => Err(BridgeError::new("unsupported", "macOS does not send signed writes")),
            Some("noResponse") => {
                // Nobody answers, so only wait until there is room to send.
                let until = Instant::now() + Duration::from_secs(10);
                loop {
                    let sent = on_queue(|s| {
                        let (peripheral, c) = s.characteristic(&at)?;
                        let room = unsafe { peripheral.canSendWriteWithoutResponse() };
                        if room {
                            let kind = CBCharacteristicWriteType::WithoutResponse;
                            unsafe { peripheral.writeValue_forCharacteristic_type(&NSData::with_bytes(&data), &c, kind) };
                        }
                        Ok(room)
                    })?;
                    if sent {
                        return Ok(Value::Null);
                    }
                    if Instant::now() > until {
                        return Err(failed("the device takes no more data"));
                    }
                    thread::sleep(Duration::from_millis(5));
                }
            }
            _ => ask(&at.key("write"), 10, |s| {
                let (peripheral, c) = s.characteristic(&at)?;
                let kind = CBCharacteristicWriteType::WithResponse;
                unsafe { peripheral.writeValue_forCharacteristic_type(&NSData::with_bytes(&data), &c, kind) };
                Ok(())
            }),
        }
    }

    fn notify(at: &At, on: bool) -> Outcome {
        ask(&at.key("notify"), 10, |s| {
            let (peripheral, c) = s.characteristic(at)?;
            unsafe { peripheral.setNotifyValue_forCharacteristic(on, &c) };
            Ok(())
        })
    }

    fn descriptor(call: &Call) -> Outcome {
        let at = At::of(call)?;
        let id = uuid(text(call.args, "descriptor")?)?;
        let data = if call.method == "ble.writeDescriptor" { Some(bytes(call.args, "data")?) } else { None };
        // Core Bluetooth writes the notification switch only through its own call.
        if let Some(data) = data.as_ref().filter(|_| short(&id) == "2902") {
            return notify(&at, data.first().is_some_and(|b| *b != 0));
        }
        let what = if data.is_some() { "write" } else { "read" };
        ask(&format!("{} {id}", at.key(what)), 10, |s| {
            let (peripheral, c) = s.characteristic(&at)?;
            let all = unsafe { c.descriptors() };
            let found = all.iter().flat_map(|d| d.iter()).find(|d| id_of(unsafe { d.UUID() }) == id);
            let found = found.ok_or_else(|| unknown("descriptor"))?;
            match &data {
                Some(data) => unsafe { peripheral.writeValue_forDescriptor(&NSData::with_bytes(data), &found) },
                None => unsafe { peripheral.readValueForDescriptor(&found) },
            }
            Ok(())
        })
    }

    // ---- the Mac as a peripheral ----

    /// Makes `app` the one that hosts services, and waits until Core Bluetooth is ready for that.
    fn host(app: &str) -> Result<(), BridgeError> {
        let until = Instant::now() + Duration::from_secs(10);
        loop {
            let on = on_queue(|s| {
                if s.host.as_deref().is_some_and(|other| other != app) {
                    return Err(BridgeError::new("in_use", "Another app is using Bluetooth as a peripheral"));
                }
                s.host = Some(app.into());
                let Some(listener) = s.listener.clone() else { return Ok(false) };
                let server = s.server.get_or_insert_with(|| unsafe {
                    let delegate = ProtocolObject::from_ref(&*listener);
                    CBPeripheralManager::initWithDelegate_queue(CBPeripheralManager::alloc(), Some(delegate), Some(&QUEUE))
                });
                Ok(unsafe { server.state() } == CBManagerState::PoweredOn)
            })?;
            if on {
                return Ok(());
            }
            if Instant::now() > until {
                return Err(BridgeError::new("unavailable", "Bluetooth did not start"));
            }
            thread::sleep(Duration::from_millis(50));
        }
    }

    fn advertise(call: &Call) -> Outcome {
        for key in ["manufacturerData", "serviceData"] {
            if call.args.get(key).is_some_and(|v| !v.is_null()) {
                return Err(BridgeError::new("unsupported", format!("macOS does not advertise {key}")));
            }
        }
        let services = uuid_list(call.args.get("serviceUuids"))?;
        let named = call.args.get("includeDeviceName") == Some(&json!(true));
        on_queue(|s| unsafe {
            let data = NSMutableDictionary::<NSString, AnyObject>::new();
            if !services.is_empty() {
                data.insert(CBAdvertisementDataServiceUUIDsKey, &uuids(&services));
            }
            if named {
                #[allow(deprecated)] // The rest of its class is; the name is not.
                let name = NSHost::currentHost().localizedName().unwrap_or_else(|| NSString::from_str("Mac"));
                data.insert(CBAdvertisementDataLocalNameKey, &name);
            }
            if let Some(server) = &s.server {
                server.stopAdvertising();
                server.startAdvertising(Some(&data));
            }
        });
        // A later start or stop takes the place of this one's end.
        static LAST: AtomicU64 = AtomicU64::new(0);
        let this = LAST.fetch_add(1, Ordering::Relaxed) + 1;
        if let Some(ms) = int(call.args, "timeoutMs")?.filter(|ms| *ms > 0) {
            let app = call.app.id.clone();
            thread::spawn(move || {
                // Android's own longest time.
                thread::sleep(Duration::from_millis(ms.min(180_000) as u64));
                if LAST.load(Ordering::Relaxed) == this {
                    on_queue(|s| if s.host.as_ref() == Some(&app) { stop_advertising(s) });
                }
            });
        }
        Ok(Value::Null)
    }

    fn stop_advertising(s: &mut State) {
        if let Some(server) = &s.server {
            unsafe { server.stopAdvertising() };
        }
        if s.services.is_empty() {
            s.host = None;
        }
    }

    fn add_service(call: &Call) -> Outcome {
        let id = call.args.get("uuid").or_else(|| call.args.get("service")).and_then(Value::as_str);
        let id = uuid(id.ok_or_else(|| invalid("uuid required"))?)?;
        let primary = call.args.get("type").and_then(Value::as_str) != Some("secondary");
        let mut all = Vec::new();
        for c in call.args.get("characteristics").and_then(Value::as_array).into_iter().flatten() {
            let args = c.as_object().ok_or_else(|| invalid("a characteristic is an object"))?;
            let value = if args.get("value").is_some_and(|v| !v.is_null()) { bytes(args, "value")? } else { vec![] };
            // Core Bluetooth sets "broadcast" and "extended" itself and stops an app that asks for them.
            let properties = bits(c.get("properties"), &PROPERTIES, 0x02 | 0x08 | 0x10)? & !0x81;
            all.push((uuid(text(args, "uuid")?)?, properties, bits(c.get("permissions"), &PERMISSIONS, 1 | 2)?, value));
        }
        if all.is_empty() {
            return Err(invalid("a service needs characteristics"));
        }
        if on_queue(|s| s.services.contains_key(&id)) {
            return Ok(Value::Null);
        }
        ask(&format!("add {id}"), 5, |s| unsafe {
            let service = CBMutableService::initWithType_primary(CBMutableService::alloc(), &cb_uuid(&id), primary);
            let mut characteristics = HashMap::new();
            for (uuid, properties, permissions, value) in all {
                // Without a fixed value here, reads come to the delegate, which gives the latest one.
                let c = CBMutableCharacteristic::initWithType_properties_value_permissions(
                    CBMutableCharacteristic::alloc(),
                    &cb_uuid(&uuid),
                    CBCharacteristicProperties::from_bits_retain(properties as _),
                    None,
                    CBAttributePermissions::from_bits_retain(permissions as _),
                );
                s.values.insert((id.clone(), uuid.clone()), value);
                characteristics.insert(uuid, c);
            }
            let list: Vec<Retained<CBCharacteristic>> = characteristics.values().map(|c| Retained::into_super(c.clone())).collect();
            service.setCharacteristics(Some(&NSArray::from_retained_slice(&list)));
            if let Some(server) = &s.server {
                server.addService(&service);
            }
            s.services.insert(id.clone(), Service { service, characteristics });
            Ok(())
        })
    }

    fn server_notify(call: &Call) -> Outcome {
        let app = call.app.id.as_str();
        let at = (uuid(text(call.args, "service")?)?, uuid(text(call.args, "characteristic")?)?);
        let data = bytes(call.args, "data")?;
        let only = call.args.get("deviceId").and_then(Value::as_str).map(str::to_ascii_uppercase);
        let until = Instant::now() + Duration::from_secs(5);
        loop {
            let sent = on_queue(|s| {
                if s.host.as_deref() != Some(app) {
                    return Err(failed("add the service first"));
                }
                let c = s.services.get(&at.0).and_then(|service| service.characteristics.get(&at.1));
                let c = c.ok_or_else(|| failed("no such characteristic"))?;
                let to: Vec<_> = s.centrals.iter()
                    .filter(|(id, central)| only.as_ref().is_none_or(|o| o == *id) && central.1.contains(&at))
                    .map(|(_, central)| central.0.clone())
                    .collect();
                if to.is_empty() {
                    return if only.is_some() { Err(failed("that device is not subscribed")) } else { Ok(Some(0)) };
                }
                let list = NSArray::from_retained_slice(&to);
                let sent = s.server.as_ref().is_some_and(|server| unsafe {
                    server.updateValue_forCharacteristic_onSubscribedCentrals(&NSData::with_bytes(&data), c, Some(&list))
                });
                Ok(sent.then_some(to.len()))
            })?;
            // Not sent means that the queue is full for now.
            match sent {
                Some(count) => return Ok(json!({ "sent": count })),
                None if Instant::now() > until => return Err(failed("serverNotify failed")),
                None => thread::sleep(Duration::from_millis(5)),
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn uuids_have_one_form() {
        assert_eq!(uuid("180D").unwrap(), "0000180d-0000-1000-8000-00805f9b34fb");
        assert_eq!(short(&uuid("180D").unwrap()), "180d");
        assert_eq!(short(&uuid("12345678").unwrap()), "12345678");
        let own = "6e400001-b5a3-f393-e0a9-e50e24dcca9e";
        assert_eq!((uuid(own).unwrap().as_str(), short(own)), (own, own));
        // Core Bluetooth stops the process for a bad one.
        for bad in ["", "zzzz", "180", "6e400001xb5a3-f393-e0a9-e50e24dcca9e"] {
            assert!(uuid(bad).is_err(), "{bad}");
        }
    }

    #[test]
    fn names_become_bits() {
        assert_eq!(bits(Some(&json!(["read", "notify"])), &PROPERTIES, 0).unwrap(), 0x12);
        assert_eq!(bits(None, &PERMISSIONS, 3).unwrap(), 3);
        assert!(bits(Some(&json!(["reed"])), &PROPERTIES, 0).is_err());
    }

    #[test]
    fn a_filter_needs_all_it_names() {
        let seen = Seen {
            id: "A".into(), name: "Heart 1".into(), services: vec![uuid("180d").unwrap()], maker: Some((76, vec![1, 2, 3])),
        };
        let fits = |f: Value| Filter::read(&f).unwrap().fits(&seen);
        for good in [
            json!({}), json!({ "namePrefix": "Heart" }), json!({ "services": ["180D"], "address": "a" }),
            json!({ "manufacturerId": 76 }), json!({ "manufacturerId": 76, "manufacturerData": { "$bytes": "AQI=" } }),
        ] {
            assert!(fits(good.clone()), "{good}");
        }
        for bad in [
            json!({ "name": "Heart" }), json!({ "services": ["180D"], "name": "x" }), json!({ "manufacturerId": 77 }),
            json!({ "manufacturerId": 76, "manufacturerData": { "$bytes": "Ag==" } }),
        ] {
            assert!(!fits(bad.clone()), "{bad}");
        }
    }
}
