//! wifi.* on Linux. NetworkManager and iwd both live on the system bus; the one that owns its name when the call comes
//! answers (Omarchy runs iwd alone). Every call has a timeout, and a passphrase goes only to the network the user
//! confirmed.
use crate::types::{BridgeError, Outcome};
use serde_json::{json, Value};
use std::{
    collections::HashMap,
    env, fs,
    os::unix::fs::PermissionsExt,
    process::{Child, Command, Stdio},
    sync::{atomic::{AtomicU64, Ordering}, Mutex},
    thread,
    time::Duration,
};
use zbus::{
    blocking::{fdo::DBusProxy, Connection, Proxy},
    names::BusName,
    zvariant::{ObjectPath, OwnedObjectPath, OwnedValue, Value as Variant},
};

/// Every call to the bus gives up after this long, so a stuck Wi-Fi service is an error, not a hung worker.
const METHOD_TIMEOUT: Duration = Duration::from_secs(10);
const NM: &str = "org.freedesktop.NetworkManager";
const NM_PATH: &str = "/org/freedesktop/NetworkManager";
const NM_DEVICE: &str = "org.freedesktop.NetworkManager.Device";
const NM_WIRELESS: &str = "org.freedesktop.NetworkManager.Device.Wireless";
const NM_AP: &str = "org.freedesktop.NetworkManager.AccessPoint";
const NM_SETTINGS: &str = "org.freedesktop.NetworkManager.Settings";
const NM_CONNECTION: &str = "org.freedesktop.NetworkManager.Settings.Connection";
const NM_DEVICE_WIFI: u32 = 2;
// NM_802_11_AP_FLAGS_PRIVACY, and the key-management bits of WpaFlags and RsnFlags.
const NM_PRIVACY: u32 = 0x1;
const NM_KEY_PSK: u32 = 0x100;
const NM_KEY_8021X: u32 = 0x200;
const NM_KEY_SAE: u32 = 0x400;
const NM_KEY_OWE: u32 = 0x800 | 0x1000;
const IWD: &str = "net.connman.iwd";
const IWD_MANAGER: &str = "/net/connman/iwd";
const IWD_AGENTS: &str = "net.connman.iwd.AgentManager";
const IWD_DEVICE: &str = "net.connman.iwd.Device";
const IWD_STATION: &str = "net.connman.iwd.Station";
const IWD_NETWORK: &str = "net.connman.iwd.Network";
const IWD_BSS: &str = "net.connman.iwd.BasicServiceSet";
const IWD_DIAGNOSTICS: &str = "net.connman.iwd.Diagnostics";
const OBJECT_MANAGER: &str = "org.freedesktop.DBus.ObjectManager";

pub fn scan() -> Outcome {
    let bus = system_bus()?;
    match backend(&bus)? {
        Backend::NetworkManager => nm_scan(&bus),
        Backend::Iwd => iwd_scan(&bus),
    }
}

pub fn info() -> Outcome {
    let bus = system_bus()?;
    match backend(&bus)? {
        Backend::NetworkManager => nm_info(&bus),
        Backend::Iwd => iwd_info(&bus),
    }
}

/// Joins a network the user confirmed. The caller has checked the lengths and characters.
pub fn join(ssid: &str, password: Option<&str>) -> Outcome {
    let bus = system_bus()?;
    match backend(&bus)? {
        Backend::NetworkManager => nm_join(&bus, ssid, password),
        Backend::Iwd => iwd_join(&bus, ssid, password),
    }
}

/// Opens the desktop's own network settings, or the NetworkManager editor, in a process of its own.
pub fn open_panel() -> Outcome {
    let desktop = env::var("XDG_CURRENT_DESKTOP").unwrap_or_default().to_ascii_lowercase();
    let mut programs: Vec<(&str, &[&str])> = Vec::new();
    if desktop.split(':').any(|d| d == "gnome") {
        programs.push(("gnome-control-center", &["wifi"]));
    }
    if desktop.split(':').any(|d| d == "kde") {
        programs.push(("systemsettings", &["kcm_networkmanagement"]));
    }
    programs.push(("nm-connection-editor", &[]));
    // iwd has no panel of its own; impala is a terminal program, so it is not started from here.
    let Some((program, args)) = programs.into_iter().find(|(program, _)| on_path(program)) else {
        return Err(BridgeError::new("unavailable", "No Wi-Fi settings program was found on this desktop"));
    };
    let child = Command::new(program)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|_| BridgeError::new("unavailable", "The Wi-Fi settings did not open"))?;
    reap(child);
    Ok(Value::Null)
}

/// Waits for a started program in the background, so it does not stay a zombie of this process.
fn reap(mut child: Child) {
    thread::spawn(move || {
        let _ = child.wait();
    });
}

fn on_path(program: &str) -> bool {
    env::var_os("PATH").is_some_and(|paths| {
        env::split_paths(&paths).any(|dir| {
            fs::metadata(dir.join(program)).is_ok_and(|m| m.is_file() && m.permissions().mode() & 0o111 != 0)
        })
    })
}

enum Backend {
    NetworkManager,
    Iwd,
}

/// NetworkManager when it runs, else iwd. Asked on each call, so a service started later is found.
fn backend(bus: &Connection) -> Result<Backend, BridgeError> {
    let dbus = DBusProxy::new(bus).map_err(|_| unavailable("There is no D-Bus service here"))?;
    let owned = |name: &str| {
        BusName::try_from(name).ok().and_then(|n| dbus.name_has_owner(n).ok()).unwrap_or(false)
    };
    if owned(NM) {
        Ok(Backend::NetworkManager)
    } else if owned(IWD) {
        Ok(Backend::Iwd)
    } else {
        Err(unavailable("Neither NetworkManager nor iwd is running, so Wi-Fi cannot be used here"))
    }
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
        .map_err(|_| unavailable("There is no system bus on this computer"))?;
    *bus = Some(connection.clone());
    Ok(connection)
}

fn unavailable(message: &str) -> BridgeError {
    BridgeError::new("unavailable", message)
}

fn failed(_: zbus::Error) -> BridgeError {
    BridgeError::new("failed", "The Wi-Fi service did not give an answer")
}

fn proxy<'a>(bus: &'a Connection, dest: &'a str, path: &'a str, iface: &'a str) -> Result<Proxy<'a>, BridgeError> {
    Proxy::new(bus, dest, path, iface).map_err(failed)
}

fn prop<T>(proxy: &Proxy<'_>, name: &str) -> Result<T, BridgeError>
where
    T: TryFrom<OwnedValue>,
    zbus::Error: From<<T as TryFrom<OwnedValue>>::Error>,
{
    proxy.get_property(name).map_err(failed)
}

/// A value from a dictionary of D-Bus variants, when it is there and of the type asked for.
fn owned<T: TryFrom<OwnedValue>>(value: Option<&OwnedValue>) -> Option<T> {
    T::try_from(value?.try_clone().ok()?).ok()
}

/// A SSID or a name as text; empty (a hidden network) is null.
fn text_or_null(bytes: &[u8]) -> Value {
    let text = String::from_utf8_lossy(bytes);
    if text.is_empty() { Value::Null } else { Value::String(text.into_owned()) }
}

/// The band of a centre frequency in MHz.
fn band(mhz: u32) -> Option<&'static str> {
    match mhz {
        2400..=2500 => Some("2.4 GHz"),
        4900..=5900 => Some("5 GHz"),
        5925..=7125 => Some("6 GHz"),
        _ => None,
    }
}

/// The strongest security a NetworkManager access point offers, as the contract names it.
fn nm_security(flags: u32, wpa: u32, rsn: u32) -> &'static str {
    let keys = wpa | rsn;
    if keys & NM_KEY_8021X != 0 {
        "enterprise"
    } else if rsn & NM_KEY_SAE != 0 && rsn & NM_KEY_PSK != 0 {
        "wpa2-wpa3"
    } else if rsn & NM_KEY_SAE != 0 {
        "wpa3"
    } else if keys & NM_KEY_OWE != 0 {
        "owe"
    } else if rsn & NM_KEY_PSK != 0 {
        "wpa2"
    } else if wpa & NM_KEY_PSK != 0 {
        "wpa"
    } else if flags & NM_PRIVACY != 0 {
        "wep"
    } else {
        "open"
    }
}

/// iwd's network types. `None` for a type this build does not know, rather than a guess.
fn iwd_security(kind: &str) -> Option<&'static str> {
    match kind {
        "open" => Some("open"),
        "wep" => Some("wep"),
        "psk" => Some("wpa2"),
        "sae" => Some("wpa3"),
        "8021x" => Some("enterprise"),
        _ => None,
    }
}

// ---- NetworkManager ----

fn nm_device(bus: &Connection) -> Result<OwnedObjectPath, BridgeError> {
    let root = proxy(bus, NM, NM_PATH, NM)?;
    let devices: Vec<OwnedObjectPath> = root.call("GetDevices", &()).map_err(failed)?;
    for device in devices {
        let props = proxy(bus, NM, device.as_str(), NM_DEVICE)?;
        let kind: u32 = prop(&props, "DeviceType")?;
        if kind == NM_DEVICE_WIFI {
            return Ok(device.clone());
        }
    }
    Err(unavailable("This computer has no Wi-Fi device"))
}

/// Asks for a fresh scan and waits a little for its results, as NetworkManager takes a few seconds. `fresh` is
/// false when NetworkManager refused the request or no new results came in time.
fn nm_scan(bus: &Connection) -> Outcome {
    let device = nm_device(bus)?;
    let wireless = proxy(bus, NM, device.as_str(), NM_WIRELESS)?;
    let before: i64 = prop(&wireless, "LastScan")?;
    let asked = wireless.call::<_, _, ()>("RequestScan", &HashMap::<&str, Variant>::new()).is_ok();
    let mut fresh = false;
    for _ in 0..25 {
        if !asked {
            break;
        }
        thread::sleep(Duration::from_millis(200));
        if prop::<i64>(&wireless, "LastScan")? != before {
            fresh = true;
            break;
        }
    }
    let paths: Vec<OwnedObjectPath> = prop(&wireless, "AccessPoints")?;
    let mut rows: Vec<(u8, Value)> = Vec::new();
    for path in paths {
        if let Ok(row) = nm_access_point(bus, path.as_str()) {
            rows.push(row);
        }
    }
    rows.sort_by_key(|row| std::cmp::Reverse(row.0));
    let networks: Vec<Value> = rows.into_iter().map(|row| row.1).collect();
    Ok(json!({ "fresh": fresh, "networks": networks }))
}

/// One access point: its strength (for the order only) and the contract's row. NetworkManager gives a percentage,
/// not dBm, so `level` is null here.
fn nm_access_point(bus: &Connection, path: &str) -> Result<(u8, Value), BridgeError> {
    let ap = proxy(bus, NM, path, NM_AP)?;
    let ssid: Vec<u8> = prop(&ap, "Ssid")?;
    let bssid: String = prop(&ap, "HwAddress")?;
    let strength: u8 = prop(&ap, "Strength")?;
    let mhz: u32 = prop(&ap, "Frequency")?;
    let flags: u32 = prop(&ap, "Flags")?;
    let wpa: u32 = prop(&ap, "WpaFlags")?;
    let rsn: u32 = prop(&ap, "RsnFlags")?;
    let row = json!({
        "ssid": text_or_null(&ssid),
        "bssid": bssid,
        "level": Value::Null,
        "frequency": (mhz > 0).then_some(mhz),
        "band": band(mhz),
        "security": nm_security(flags, wpa, rsn),
    });
    Ok((strength, row))
}

fn nm_info(bus: &Connection) -> Outcome {
    let device = nm_device(bus)?;
    let wireless = proxy(bus, NM, device.as_str(), NM_WIRELESS)?;
    let kbps: u32 = prop(&wireless, "Bitrate")?;
    let link_speed = (kbps > 0).then_some(i64::from(kbps / 1000));
    let active: OwnedObjectPath = prop(&wireless, "ActiveAccessPoint")?;
    if active.as_str() == "/" {
        return Ok(json!({ "ssid": null, "bssid": null, "rssi": null, "linkSpeed": link_speed }));
    }
    let ap = proxy(bus, NM, active.as_str(), NM_AP)?;
    let ssid: Vec<u8> = prop(&ap, "Ssid")?;
    let bssid: String = prop(&ap, "HwAddress")?;
    // NetworkManager gives a percentage, not dBm, so `rssi` is null here.
    Ok(json!({ "ssid": text_or_null(&ssid), "bssid": bssid, "rssi": null, "linkSpeed": link_speed }))
}

/// Joins through a new connection profile. A profile that already has this SSID means the network is known: that is
/// reported as `duplicate` and nothing changes.
///
/// DEVICE-UNCHECKED (wifi): joining is untested here, on purpose. Check that a suggested open network and a
/// WPA2 one connect, and that a second suggestion of the same SSID says `duplicate`.
fn nm_join(bus: &Connection, ssid: &str, password: Option<&str>) -> Outcome {
    let settings = proxy(bus, NM, NM_PATH, NM_SETTINGS)?;
    let known: Vec<OwnedObjectPath> = settings.call("ListConnections", &()).map_err(failed)?;
    for path in known {
        let connection = proxy(bus, NM, path.as_str(), NM_CONNECTION)?;
        let all: HashMap<String, HashMap<String, OwnedValue>> = connection.call("GetSettings", &()).map_err(failed)?;
        let group = |name: &str| all.get(name);
        let id: Option<String> = owned(group("connection").and_then(|g| g.get("id")));
        let kind: Option<String> = owned(group("connection").and_then(|g| g.get("type")));
        if id.as_deref() == Some(ssid) && kind.as_deref() == Some("802-11-wireless") {
            return Ok(json!({ "status": "duplicate" }));
        }
    }
    let device = nm_device(bus)?;
    let uuid = new_uuid()?;
    let mut all: HashMap<&str, HashMap<&str, Variant>> = HashMap::new();
    all.insert(
        "connection",
        HashMap::from([
            ("id", Variant::from(ssid)),
            ("type", Variant::from("802-11-wireless")),
            ("uuid", Variant::from(uuid.as_str())),
        ]),
    );
    all.insert(
        "802-11-wireless",
        HashMap::from([("ssid", Variant::from(ssid.as_bytes().to_vec())), ("mode", Variant::from("infrastructure"))]),
    );
    if let Some(password) = password {
        all.insert(
            "802-11-wireless-security",
            HashMap::from([("key-mgmt", Variant::from("wpa-psk")), ("psk", Variant::from(password))]),
        );
    }
    all.insert("ipv4", HashMap::from([("method", Variant::from("auto"))]));
    all.insert("ipv6", HashMap::from([("method", Variant::from("auto"))]));
    let root = proxy(bus, NM, NM_PATH, NM)?;
    let no_specific = ObjectPath::from_static_str_unchecked("/");
    let _: (OwnedObjectPath, OwnedObjectPath) = root
        .call("AddAndActivateConnection", &(all, device, no_specific))
        .map_err(|_| BridgeError::new("failed", "NetworkManager did not add the network"))?;
    Ok(json!({ "status": "added" }))
}

/// A random RFC 4122 version 4 UUID, for a new connection profile.
fn new_uuid() -> Result<String, BridgeError> {
    let mut bytes = [0u8; 16];
    getrandom::fill(&mut bytes).map_err(|_| BridgeError::new("failed", "No random numbers on this computer"))?;
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    let groups = [0..4, 4..6, 6..8, 8..10, 10..16];
    Ok(groups
        .map(|range| bytes[range].iter().map(|b| format!("{b:02x}")).collect::<String>())
        .join("-"))
}

// ---- iwd ----

type Objects = HashMap<OwnedObjectPath, HashMap<String, HashMap<String, OwnedValue>>>;

fn iwd_objects(bus: &Connection) -> Result<Objects, BridgeError> {
    let manager = proxy(bus, IWD, "/", OBJECT_MANAGER)?;
    manager.call("GetManagedObjects", &()).map_err(failed)
}

/// The Wi-Fi station of the computer, which must be on.
fn iwd_station(bus: &Connection) -> Result<OwnedObjectPath, BridgeError> {
    let objects = iwd_objects(bus)?;
    let station = objects
        .iter()
        .find(|(_, interfaces)| interfaces.contains_key(IWD_STATION))
        .map(|(path, _)| path.clone())
        .ok_or_else(|| unavailable("iwd has no Wi-Fi device: is Wi-Fi switched on?"))?;
    let device = proxy(bus, IWD, station.as_str(), IWD_DEVICE)?;
    let powered: bool = prop(&device, "Powered")?;
    if !powered {
        return Err(unavailable("Wi-Fi is off"));
    }
    Ok(station.clone())
}

/// Asks iwd for a scan, then waits until it reports that it has finished. `fresh` is false when iwd refused.
fn iwd_scan(bus: &Connection) -> Outcome {
    let path = iwd_station(bus)?;
    let station = proxy(bus, IWD, path.as_str(), IWD_STATION)?;
    let fresh = station.call::<_, _, ()>("Scan", &()).is_ok();
    if fresh {
        for _ in 0..40 {
            thread::sleep(Duration::from_millis(250));
            if !matches!(prop::<bool>(&station, "Scanning"), Ok(true)) {
                break;
            }
        }
    }
    let ordered: Vec<(OwnedObjectPath, i16)> = station.call("GetOrderedNetworks", &()).map_err(failed)?;
    let mut networks = Vec::new();
    for (network, signal) in ordered {
        let props = proxy(bus, IWD, network.as_str(), IWD_NETWORK)?;
        let name: String = prop(&props, "Name")?;
        let kind: String = prop(&props, "Type")?;
        networks.push(json!({
            "ssid": text_or_null(name.as_bytes()),
            "bssid": null,
            // iwd gives the signal in hundredths of a dBm.
            "level": i64::from(signal) / 100,
            "frequency": null,
            "band": null,
            "security": iwd_security(&kind),
        }));
    }
    Ok(json!({ "fresh": fresh, "networks": networks }))
}

/// The connected network, with the access point's address and the link figures iwd's diagnostics give. Anything
/// iwd does not report is null.
///
/// DEVICE-UNCHECKED (wifi): the Diagnostics keys (RSSI, TxBitrate in 100 kbit/s units) and the BSS address are
/// written from iwd's documentation and not checked on a machine with iwd.
fn iwd_info(bus: &Connection) -> Outcome {
    let path = iwd_station(bus)?;
    let station = proxy(bus, IWD, path.as_str(), IWD_STATION)?;
    let state: String = prop(&station, "State")?;
    if state != "connected" {
        return Ok(json!({ "ssid": null, "bssid": null, "rssi": null, "linkSpeed": null }));
    }
    let network: OwnedObjectPath = prop(&station, "ConnectedNetwork")?;
    let props = proxy(bus, IWD, network.as_str(), IWD_NETWORK)?;
    let name: String = prop(&props, "Name")?;
    let access_point: OwnedObjectPath = prop(&station, "ConnectedAccessPoint")?;
    let bss = proxy(bus, IWD, access_point.as_str(), IWD_BSS)?;
    let bssid = prop::<String>(&bss, "Address").ok();
    let diagnostics = proxy(bus, IWD, path.as_str(), IWD_DIAGNOSTICS)?;
    let values: HashMap<String, OwnedValue> = diagnostics.call("GetDiagnostics", &()).unwrap_or_default();
    let rssi: Option<i16> = owned(values.get("RSSI"));
    let link_speed = owned::<u32>(values.get("TxBitrate")).map(|hundred_kbps| i64::from(hundred_kbps / 10_000));
    Ok(json!({ "ssid": text_or_null(name.as_bytes()), "bssid": bssid, "rssi": rssi, "linkSpeed": link_speed }))
}

/// Joins a network iwd knows from its scan. A passphrase is answered to iwd through an agent that serves only this
/// one network, and that agent is gone when the call ends.
///
/// DEVICE-UNCHECKED (wifi): joining through iwd is untested here, on purpose: the agent's answer, the Connect timeout
/// and the agent's removal need a real Wi-Fi network to check.
fn iwd_join(bus: &Connection, ssid: &str, password: Option<&str>) -> Outcome {
    let path = iwd_station(bus)?;
    let station = proxy(bus, IWD, path.as_str(), IWD_STATION)?;
    let ordered: Vec<(OwnedObjectPath, i16)> = station.call("GetOrderedNetworks", &()).map_err(failed)?;
    let mut found = None;
    for (network, _) in ordered {
        let props = proxy(bus, IWD, network.as_str(), IWD_NETWORK)?;
        if prop::<String>(&props, "Name")? == ssid {
            let kind: String = prop(&props, "Type")?;
            let connected: bool = prop(&props, "Connected")?;
            found = Some((network.clone(), kind, connected));
            break;
        }
    }
    let (network, kind, connected) = found.ok_or_else(|| unavailable("That network is not in range"))?;
    if connected {
        return Ok(json!({ "status": "duplicate" }));
    }
    let network_proxy = proxy(bus, IWD, network.as_str(), IWD_NETWORK)?;
    match kind.as_str() {
        "open" => connect(bus, &network_proxy, None, &network),
        "psk" | "sae" => {
            let passphrase = password.ok_or_else(|| BridgeError::new("invalid_args", "This network needs a passphrase"))?;
            connect(bus, &network_proxy, Some(passphrase), &network)
        }
        _ => Err(BridgeError::new("unsupported", "This kind of Wi-Fi network cannot be joined from here")),
    }
}

/// Answers iwd's passphrase question for one network only, and only to iwd itself. The agent lives for one connect, so
/// `iwd` is the unique name of iwd's owner at that time; any other program on the bus gets no passphrase.
struct Agent {
    network: OwnedObjectPath,
    passphrase: String,
    iwd: String,
}

#[zbus::interface(name = "net.connman.iwd.Agent")]
impl Agent {
    fn release(&self) {}

    fn request_passphrase(
        &self,
        network: OwnedObjectPath,
        #[zbus(header)] header: zbus::message::Header<'_>,
    ) -> zbus::fdo::Result<String> {
        let from = header.sender().map(|sender| sender.as_str());
        if from != Some(self.iwd.as_str()) {
            return Err(zbus::fdo::Error::AccessDenied("Only iwd may ask for the passphrase".into()));
        }
        if network == self.network {
            Ok(self.passphrase.clone())
        } else {
            Err(zbus::fdo::Error::Failed("The passphrase is only for the network the user chose".into()))
        }
    }

    fn cancel(&self, _reason: String) {}
}

static AGENT_NUMBER: AtomicU64 = AtomicU64::new(1);

fn connect(bus: &Connection, network: &Proxy<'_>, passphrase: Option<&str>, path: &OwnedObjectPath) -> Outcome {
    let object_server = bus.object_server();
    let agent_path = format!("/app/barebone/wifi/agent{}", AGENT_NUMBER.fetch_add(1, Ordering::Relaxed));
    let Ok(agent_object) = ObjectPath::try_from(agent_path.as_str()) else {
        return Err(BridgeError::new("failed", "The Wi-Fi agent could not be named"));
    };
    let registered = if let Some(passphrase) = passphrase {
        let dbus = DBusProxy::new(bus).map_err(failed)?;
        let not_running = || unavailable("iwd, the Wi-Fi service, is not running");
        let iwd_name = BusName::try_from(IWD).map_err(|_| not_running())?;
        let iwd = dbus.get_name_owner(iwd_name).map_err(|_| not_running())?.to_string();
        object_server
            .at(
                agent_path.as_str(),
                Agent { network: path.clone(), passphrase: passphrase.to_string(), iwd },
            )
            .map_err(failed)?;
        let manager = proxy(bus, IWD, IWD_MANAGER, IWD_AGENTS)?;
        manager.call::<_, _, ()>("RegisterAgent", &agent_object).is_ok()
    } else {
        false
    };
    let result = if passphrase.is_some() && !registered {
        Err(BridgeError::new("failed", "iwd did not take the Wi-Fi agent"))
    } else {
        network
            .call::<_, _, ()>("Connect", &())
            .map(|_| json!({ "status": "added" }))
            .map_err(|_| BridgeError::new("failed", "The network did not accept the connection"))
    };
    if registered {
        if let Ok(manager) = proxy(bus, IWD, IWD_MANAGER, IWD_AGENTS) {
            let _ = manager.call::<_, _, ()>("UnregisterAgent", &agent_object);
        }
    }
    if passphrase.is_some() {
        let _ = object_server.remove::<Agent, _>(agent_path.as_str());
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn networkmanager_security() {
        assert_eq!(nm_security(0, 0, 0), "open");
        assert_eq!(nm_security(NM_PRIVACY, 0, 0), "wep");
        assert_eq!(nm_security(NM_PRIVACY, 0, NM_KEY_PSK), "wpa2");
        assert_eq!(nm_security(NM_PRIVACY, NM_KEY_PSK, 0), "wpa");
        assert_eq!(nm_security(NM_PRIVACY, 0, NM_KEY_PSK | NM_KEY_SAE), "wpa2-wpa3");
        assert_eq!(nm_security(NM_PRIVACY, 0, NM_KEY_SAE), "wpa3");
        assert_eq!(nm_security(NM_PRIVACY, 0, NM_KEY_OWE), "owe");
        assert_eq!(nm_security(NM_PRIVACY, 0, NM_KEY_8021X), "enterprise");
    }

    #[test]
    fn iwd_security_names() {
        let all = ["open", "psk", "sae", "8021x", "wep"].map(iwd_security);
        assert_eq!(all, [Some("open"), Some("wpa2"), Some("wpa3"), Some("enterprise"), Some("wep")]);
        assert_eq!(iwd_security("unknown"), None);
    }

    #[test]
    fn bands_from_frequencies() {
        assert_eq!([2412, 5180, 5975, 0].map(band), [Some("2.4 GHz"), Some("5 GHz"), Some("6 GHz"), None]);
    }

    #[test]
    fn hidden_names_are_null() {
        assert_eq!(text_or_null(b""), Value::Null);
        assert_eq!(text_or_null(b"Home"), json!("Home"));
    }

    #[test]
    fn uuids_look_like_version_4() {
        let id = new_uuid().unwrap();
        assert_eq!(id.len(), 36);
        assert_eq!(id.as_bytes()[14], b'4');
        assert!(matches!(id.as_bytes()[19], b'8' | b'9' | b'a' | b'b'));
        assert_eq!(id.matches('-').count(), 4);
    }

    /// Needs NetworkManager or iwd running. Prints counts only, never the network names.
    #[test]
    #[ignore = "needs NetworkManager or iwd running"]
    fn live_scan_and_info() {
        let bus = system_bus().expect("system bus");
        let kind = match backend(&bus) {
            Ok(Backend::NetworkManager) => "NetworkManager",
            Ok(Backend::Iwd) => "iwd",
            Err(e) => panic!("no backend: {}", e.message),
        };
        let scan = scan().expect("scan");
        let networks = scan["networks"].as_array().map_or(0, |a| a.len());
        println!("backend {kind}: fresh {} networks {networks}", scan["fresh"]);
        let info = info().expect("info");
        println!("connected: {}", info["ssid"].is_string());
    }
}
