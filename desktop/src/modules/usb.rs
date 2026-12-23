//! usb.*: USB devices, as on Android and in WebUSB. A device that a driver uses (a keyboard, a disk) can be listed but
//! its interfaces are busy. On Linux, opening a device needs access to /dev/bus/usb, given by a udev rule.
use super::{bytes, int, invalid, text, wire, Call};
use crate::{events, types::{BridgeError, Outcome}};
use nusb::{
    descriptors::{InterfaceDescriptor, TransferType},
    transfer::{Buffer, Bulk, ControlIn, ControlOut, ControlType, Direction, BulkOrInterrupt, In, Interrupt, Out, Recipient, TransferError},
    Device, DeviceId, DeviceInfo, Interface, MaybeFuture,
};
use serde_json::{json, Map, Value};
use std::{collections::HashMap, sync::{LazyLock, Mutex, MutexGuard}, thread, time::Duration};

const MAX_TRANSFER: usize = 64 * 1024;

struct Open {
    app: String,
    id: DeviceId,
    device: Device,
    claimed: HashMap<u8, Interface>,
}

/// By device name.
static OPEN: LazyLock<Mutex<HashMap<String, Open>>> = LazyLock::new(Default::default);

fn open_devices() -> MutexGuard<'static, HashMap<String, Open>> {
    OPEN.lock().unwrap_or_else(|e| e.into_inner())
}

fn failed(e: impl std::fmt::Display) -> BridgeError {
    BridgeError::new("failed", e.to_string())
}

pub fn invoke(call: &Call) -> Outcome {
    match call.method {
        "usb.list" => Ok(devices()?.iter().map(describe).collect()),
        // macOS and Linux do not ask per device; the user already allowed the app USB.
        "usb.requestPermission" => {
            let name = text(call.args, "deviceName")?;
            Ok(json!({ "granted": devices()?.iter().any(|d| name_of(d) == name) }))
        }
        "usb.open" => open(call),
        "usb.close" => {
            let name = call.args.get("deviceName").and_then(Value::as_str);
            open_devices().retain(|k, o| o.app != call.app.id || name.is_some_and(|n| n != k));
            Ok(Value::Null)
        }
        "usb.claimInterface" => {
            let (device, number) = (owned(call)?.0, interface_number(call)?);
            // Taking a device away from its macOS driver works only for a program with special rights. Linux never
            // detaches a kernel driver: a keyboard or a disk would lose it, so force is only a plain claim there.
            let busy = |e| BridgeError::new("in_use", format!("Interface {number} is busy: {e}"));
            let forced = cfg!(target_os = "macos") && call.args.get("force") == Some(&json!(true));
            let interface = if forced {
                device.detach_and_claim_interface(number).wait()
            } else {
                device.claim_interface(number).wait()
            };
            let interface = interface.map_err(busy)?;
            if let Some(open) = open_devices().get_mut(text(call.args, "deviceName")?) {
                open.claimed.insert(number, interface);
            }
            Ok(Value::Null)
        }
        "usb.releaseInterface" => {
            owned(call)?;
            let number = interface_number(call)?;
            if let Some(open) = open_devices().get_mut(text(call.args, "deviceName")?) {
                open.claimed.remove(&number);
            }
            Ok(Value::Null)
        }
        "usb.controlTransfer" => control(call),
        "usb.bulkTransfer" => endpoint(call, TransferType::Bulk),
        "usb.interruptTransfer" => endpoint(call, TransferType::Interrupt),
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

pub fn release(app: &str) {
    open_devices().retain(|_, o| o.app != app);
}

fn devices() -> Result<Vec<DeviceInfo>, BridgeError> {
    Ok(nusb::list_devices().wait().map_err(failed)?.collect())
}

fn name_of(device: &DeviceInfo) -> String {
    format!("usb/{}/{}", device.bus_id(), device.device_address())
}

fn describe(info: &DeviceInfo) -> Value {
    let name = name_of(info);
    let held = open_devices().get(&name).map(|o| o.device.clone());
    // The endpoints can only be read from the device itself.
    let device = held.or_else(|| info.open().wait().ok());
    let interfaces: Vec<Value> = match device.as_ref().and_then(|d| d.active_configuration().ok()) {
        Some(config) => config.interfaces().flat_map(|i| i.alt_settings().map(|a| interface(&a)).collect::<Vec<_>>()).collect(),
        None => info.interfaces().map(|i| json!({
            "interface": i.interface_number(), "alternate": 0, "class": i.class(), "subclass": i.subclass(),
            "protocol": i.protocol(), "endpoints": [],
        })).collect(),
    };
    let mut out = json!({
        "deviceName": name,
        "vendorId": info.vendor_id(),
        "productId": info.product_id(),
        "deviceClass": info.class(),
        "interfaces": interfaces,
    });
    for (key, value) in [("productName", info.product_string()), ("manufacturerName", info.manufacturer_string())] {
        if let Some(value) = value {
            out[key] = json!(value);
        }
    }
    out
}

fn interface(i: &InterfaceDescriptor) -> Value {
    let endpoints: Vec<Value> = i.endpoints().map(|e| json!({
        "address": e.address(),
        "direction": if e.direction() == Direction::In { "in" } else { "out" },
        "type": match e.transfer_type() {
            TransferType::Bulk => "bulk",
            TransferType::Interrupt => "interrupt",
            TransferType::Isochronous => "isochronous",
            TransferType::Control => "control",
        },
        "packetSize": e.max_packet_size(),
    })).collect();
    json!({
        "interface": i.interface_number(), "alternate": i.alternate_setting(), "class": i.class(), "subclass": i.subclass(),
        "protocol": i.protocol(), "endpoints": endpoints,
    })
}

fn open(call: &Call) -> Outcome {
    let name = text(call.args, "deviceName")?;
    let info = devices()?.into_iter().find(|d| name_of(d) == name).ok_or_else(|| invalid("device not attached"))?;
    if let Some(open) = open_devices().get(name) {
        if open.app != call.app.id {
            return Err(BridgeError::new("not_granted", "device is open in another web app"));
        }
    }
    let device = info.open().wait().map_err(open_failed)?;
    let mut all = open_devices();
    let first = all.is_empty();
    all.insert(name.into(), Open { app: call.app.id.clone(), id: info.id(), device, claimed: HashMap::new() });
    if first {
        thread::spawn(watch);
    }
    Ok(json!({ "opened": true }))
}

/// While a device is open: looks every second whether it is still there, and tells its app when it is not.
fn watch() {
    loop {
        thread::sleep(Duration::from_secs(1));
        let Ok(there) = devices() else { continue };
        let mut all = open_devices();
        let gone: Vec<String> =
            all.iter().filter(|(_, o)| there.iter().all(|d| d.id() != o.id)).map(|(name, _)| name.clone()).collect();
        for name in gone {
            if let Some(open) = all.remove(&name) {
                events::emit(&open.app, "usb.disconnected", json!({ "deviceName": name }));
            }
        }
        // Under the lock, so that an `open` right after this starts a new watch.
        if all.is_empty() {
            return;
        }
    }
}

/// Linux gives access to a USB device through its file under /dev/bus/usb, so a user without it is told how to get it.
fn open_failed(e: nusb::Error) -> BridgeError {
    if cfg!(target_os = "linux") && e.kind() == nusb::ErrorKind::PermissionDenied {
        return BridgeError::new(
            "os_permission_missing",
            "This user may not open the USB device. Add a udev rule that gives your user access to it (uaccess or a \
             group such as plugdev), reload the rules, then reconnect the device",
        );
    }
    failed(e)
}

fn owned(call: &Call) -> Result<(Device, Vec<Interface>), BridgeError> {
    let name = text(call.args, "deviceName")?;
    match open_devices().get(name).filter(|o| o.app == call.app.id) {
        Some(open) => Ok((open.device.clone(), open.claimed.values().cloned().collect())),
        None => Err(invalid("open the device with usb.open first")),
    }
}

fn number(args: &Map<String, Value>, key: &str, most: i64) -> Result<Option<i64>, BridgeError> {
    match int(args, key)? {
        Some(n) if !(0..=most).contains(&n) => Err(invalid(&format!("{key} must be 0 to {most}"))),
        n => Ok(n),
    }
}

fn interface_number(call: &Call) -> Result<u8, BridgeError> {
    number(call.args, "interface", 255)?.map(|n| n as u8).ok_or_else(|| invalid("interface number required"))
}

#[derive(Debug, PartialEq)]
enum Plan {
    Out(Vec<u8>),
    In(usize),
}

/// OUT with `data`, IN with `length`, whichever `address` (an endpoint or a request type) says in its top bit.
fn plan(args: &Map<String, Value>, address: u8) -> Result<Plan, BridgeError> {
    let given = |key: &str| args.get(key).is_some_and(|v| !v.is_null());
    match (address & 0x80 != 0, given("data"), given("length")) {
        (_, true, true) => Err(invalid("give data (OUT) or length (IN), not both")),
        (true, _, false) => Err(invalid("IN needs length")),
        (false, false, _) => Err(invalid("OUT needs data")),
        (true, ..) => Ok(Plan::In(number(args, "length", MAX_TRANSFER as i64)?.unwrap_or(0) as usize)),
        (false, ..) => {
            let data = bytes(args, "data")?;
            if data.len() > MAX_TRANSFER {
                return Err(invalid("a transfer is at most 65536 bytes"));
            }
            Ok(Plan::Out(data))
        }
    }
}

fn timeout(args: &Map<String, Value>) -> Result<Duration, BridgeError> {
    Ok(Duration::from_millis(int(args, "timeout")?.unwrap_or(1000).clamp(0, 10_000) as u64))
}

fn no_transfer(e: TransferError) -> BridgeError {
    failed(if e == TransferError::Cancelled { "transfer timed out".into() } else { format!("transfer failed: {e}") })
}

fn received(data: &[u8]) -> Outcome {
    Ok(json!({ "transferred": data.len(), "data": wire(data) }))
}

fn control(call: &Call) -> Outcome {
    let (device, _) = owned(call)?;
    let args = call.args;
    let byte = |key: &str| number(args, key, 255)?.map(|n| n as u8).ok_or_else(|| invalid(&format!("{key} 0 to 255 required")));
    let (kind, request) = (byte("requestType")?, byte("request")?);
    let word = |key: &str| Ok::<u16, BridgeError>(number(args, key, 0xffff)?.unwrap_or(0) as u16);
    let (value, index, timeout) = (word("value")?, word("index")?, timeout(args)?);
    let control_type = match kind >> 5 & 3 {
        0 => ControlType::Standard,
        1 => ControlType::Class,
        2 => ControlType::Vendor,
        _ => return Err(invalid("requestType has no such type")),
    };
    let recipient = match kind & 31 {
        0 => Recipient::Device,
        1 => Recipient::Interface,
        2 => Recipient::Endpoint,
        3 => Recipient::Other,
        _ => return Err(invalid("requestType has no such recipient")),
    };
    match plan(args, kind)? {
        Plan::In(length) => {
            let length = length.min(0xffff) as u16;
            let ask = ControlIn { control_type, recipient, request, value, index, length };
            received(&device.control_in(ask, timeout).wait().map_err(no_transfer)?)
        }
        Plan::Out(data) => {
            let ask = ControlOut { control_type, recipient, request, value, index, data: &data };
            device.control_out(ask, timeout).wait().map_err(no_transfer)?;
            Ok(json!({ "transferred": data.len() }))
        }
    }
}

fn endpoint(call: &Call, kind: TransferType) -> Outcome {
    let (_, claimed) = owned(call)?;
    let address = number(call.args, "endpoint", 255)?.ok_or_else(|| invalid("endpoint address required"))? as u8;
    let found = claimed.iter().find_map(|i| {
        let kind = i.descriptor()?.endpoints().find(|e| e.address() == address)?.transfer_type();
        Some((i, kind))
    });
    let (interface, has) = found.ok_or_else(|| invalid(&format!("endpoint {address} is not on a claimed interface")))?;
    if has != kind {
        return Err(invalid(&format!("endpoint {address} is of another type")));
    }
    let (plan, timeout) = (plan(call.args, address)?, timeout(call.args)?);
    if kind == TransferType::Bulk {
        transfer::<Bulk>(interface, address, plan, timeout)
    } else {
        transfer::<Interrupt>(interface, address, plan, timeout)
    }
}

fn transfer<T: BulkOrInterrupt>(interface: &Interface, address: u8, plan: Plan, timeout: Duration) -> Outcome {
    let busy = |e| BridgeError::new("in_use", format!("endpoint {address} is busy: {e}"));
    match plan {
        Plan::Out(data) => {
            let mut endpoint = interface.endpoint::<T, Out>(address).map_err(busy)?;
            let done = endpoint.transfer_blocking(Buffer::from(data), timeout);
            done.status.map_err(no_transfer)?;
            Ok(json!({ "transferred": done.actual_len }))
        }
        Plan::In(length) => {
            let mut endpoint = interface.endpoint::<T, In>(address).map_err(busy)?;
            // Only whole packets can be asked for.
            let packet = endpoint.max_packet_size().max(1);
            let done = endpoint.transfer_blocking(Buffer::new(length.max(1).next_multiple_of(packet)), timeout);
            let got = &done.buffer[..done.actual_len.min(done.buffer.len())];
            // What came before the time was up still counts.
            match done.status {
                Err(e) if e != TransferError::Cancelled || got.is_empty() => Err(no_transfer(e)),
                _ => received(got),
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn plans_follow_the_direction() {
        let of = |text: &str, address| plan(serde_json::from_str::<Value>(text).unwrap().as_object().unwrap(), address);
        assert_eq!(of(r#"{"length": 8}"#, 0x81).unwrap(), Plan::In(8));
        assert_eq!(of(r#"{"data": {"$bytes": "AQI="}}"#, 0x01).unwrap(), Plan::Out(vec![1, 2]));
        for (bad, address) in [
            (r#"{"length": 8}"#, 1), (r#"{"data": {"$bytes": "AQI="}}"#, 0x81), ("{}", 1), ("{}", 0x81),
            (r#"{"length": 65537}"#, 0x81), (r#"{"length": 8, "data": {"$bytes": ""}}"#, 0x81),
        ] {
            assert_eq!(of(bad, address).unwrap_err().code, "invalid_args", "{bad}");
        }
    }
}
