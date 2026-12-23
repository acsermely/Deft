//! audio.*: the Mac's output volume and output devices, through Core Audio; on Linux the default output through
//! PulseAudio's protocol (`pactl`, see audio/linux.rs). A Mac has one volume, so every stream name shows and sets that
//! one. It has no ringer mode.
use super::{int, invalid, text, Call};
use crate::types::{BridgeError, Outcome};
use serde_json::{json, Value};

#[cfg(target_os = "linux")]
mod linux;
/// The Linux backend has the Mac's function names and types, so the code below serves both.
#[cfg(target_os = "linux")]
use linux as mac;

const STREAMS: [&str; 5] = ["music", "ring", "alarm", "notification", "voiceCall"];
const MAX: i64 = 100;

pub fn invoke(call: &Call) -> Outcome {
    match call.method {
        "audio.getVolumes" => {
            let now = json!({ "value": (mac::volume()? * MAX as f32).round() as i64, "max": MAX });
            Ok(Value::Object(STREAMS.iter().map(|s| (s.to_string(), now.clone())).collect()))
        }
        "audio.setVolume" => {
            if !STREAMS.contains(&text(call.args, "stream")?) {
                return Err(invalid("stream must be one of the getVolumes names"));
            }
            let value = int(call.args, "value")?.unwrap_or(0).clamp(0, MAX);
            mac::set_volume(value as f32 / MAX as f32)?;
            Ok(json!({ "value": value, "max": MAX }))
        }
        "audio.devices" => {
            Ok(outputs()?.into_iter().map(|d| json!({ "id": d.id, "type": d.kind, "name": d.name })).collect())
        }
        "audio.route" => {
            let target = text(call.args, "target")?;
            if !["speaker", "earpiece", "bluetooth", "default"].contains(&target) {
                return Err(invalid("target must be speaker, earpiece, bluetooth or default"));
            }
            mac::route(&call.app.id, target)?;
            Ok(json!({ "target": target }))
        }
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

/// The outputs. Linux asks PulseAudio, which may be missing, so that is an error there.
fn outputs() -> Result<Vec<Device>, BridgeError> {
    #[cfg(target_os = "linux")]
    return mac::devices();
    #[cfg(not(target_os = "linux"))]
    Ok(mac::devices())
}

/// The output the user had comes back when the app that changed it goes away. On Linux, pactl can take seconds, so the
/// restore runs on its own thread and the page's close does not wait for it.
pub fn release(app: &str) {
    #[cfg(target_os = "linux")]
    {
        let app = app.to_string();
        super::clean_up(move || {
            let _ = mac::route(&app, "default");
        });
    }
    #[cfg(not(target_os = "linux"))]
    {
        let _ = mac::route(app, "default");
    }
}

#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
struct Device {
    id: u32,
    kind: &'static str,
    name: String,
}

#[cfg(target_os = "macos")]
mod mac {
    use super::*;
    use objc2::rc::Retained;
    use objc2_core_audio::*;
    use objc2_foundation::NSString;
    use std::{mem, ptr::{self, NonNull}, sync::Mutex};

    /// kAudioObjectSystemObject
    const SYSTEM: AudioObjectID = 1;
    /// kAudioHardwareServiceDeviceProperty_VirtualMainVolume, what the volume keys change. Its header is AudioToolbox's.
    const MAIN_VOLUME: u32 = u32::from_be_bytes(*b"vmvc");

    /// The app that changed the output, and the output from before.
    static BEFORE: Mutex<Option<(String, AudioObjectID)>> = Mutex::new(None);

    fn at(selector: u32, scope: u32) -> AudioObjectPropertyAddress {
        AudioObjectPropertyAddress { mSelector: selector, mScope: scope, mElement: kAudioObjectPropertyElementMain }
    }

    fn get<T: Copy>(object: AudioObjectID, selector: u32, scope: u32) -> Option<T> {
        unsafe {
            let mut address = at(selector, scope);
            let mut out: T = mem::zeroed();
            let mut size = mem::size_of::<T>() as u32;
            let done = AudioObjectGetPropertyData(
                object, NonNull::from(&mut address), 0, ptr::null(), NonNull::from(&mut size), NonNull::from(&mut out).cast(),
            );
            (done == 0).then_some(out)
        }
    }

    fn set<T: Copy>(object: AudioObjectID, selector: u32, scope: u32, mut value: T) -> bool {
        unsafe {
            let mut address = at(selector, scope);
            let size = mem::size_of::<T>() as u32;
            AudioObjectSetPropertyData(object, NonNull::from(&mut address), 0, ptr::null(), size, NonNull::from(&mut value).cast()) == 0
        }
    }

    fn size(object: AudioObjectID, selector: u32, scope: u32) -> u32 {
        let (mut address, mut size) = (at(selector, scope), 0);
        let done = unsafe {
            AudioObjectGetPropertyDataSize(object, NonNull::from(&mut address), 0, ptr::null(), NonNull::from(&mut size))
        };
        if done == 0 { size } else { 0 }
    }

    fn output() -> Result<AudioObjectID, BridgeError> {
        get(SYSTEM, kAudioHardwarePropertyDefaultOutputDevice, kAudioObjectPropertyScopeGlobal)
            .filter(|id| *id != 0)
            .ok_or_else(|| BridgeError::new("unavailable", "This Mac has no sound output"))
    }

    const FIXED: &str = "The volume of this output can't be changed from the Mac";

    pub fn volume() -> Result<f32, BridgeError> {
        get(output()?, MAIN_VOLUME, kAudioObjectPropertyScopeOutput).ok_or_else(|| BridgeError::new("unavailable", FIXED))
    }

    pub fn set_volume(value: f32) -> Result<(), BridgeError> {
        let device = output()?;
        if !set(device, MAIN_VOLUME, kAudioObjectPropertyScopeOutput, value) {
            return Err(BridgeError::new("unavailable", FIXED));
        }
        // A muted Mac stays silent whatever its volume.
        set(device, kAudioDevicePropertyMute, kAudioObjectPropertyScopeOutput, (value == 0.0) as u32);
        Ok(())
    }

    #[allow(non_upper_case_globals)]
    pub fn devices() -> Vec<Device> {
        let bytes = size(SYSTEM, kAudioHardwarePropertyDevices, kAudioObjectPropertyScopeGlobal);
        let mut ids = vec![0 as AudioObjectID; bytes as usize / mem::size_of::<AudioObjectID>()];
        let Some(first) = NonNull::new(ids.as_mut_ptr()).filter(|_| !ids.is_empty()) else { return vec![] };
        let (mut address, mut got) = (at(kAudioHardwarePropertyDevices, kAudioObjectPropertyScopeGlobal), bytes);
        unsafe {
            AudioObjectGetPropertyData(SYSTEM, NonNull::from(&mut address), 0, ptr::null(), NonNull::from(&mut got), first.cast());
        }
        ids.truncate(got as usize / mem::size_of::<AudioObjectID>());
        ids.into_iter()
            .filter(|id| size(*id, kAudioDevicePropertyStreams, kAudioObjectPropertyScopeOutput) > 0)
            .map(|id| {
                let kind = match get::<u32>(id, kAudioDevicePropertyTransportType, kAudioObjectPropertyScopeGlobal) {
                    Some(kAudioDeviceTransportTypeBuiltIn) => "speaker",
                    Some(kAudioDeviceTransportTypeBluetooth | kAudioDeviceTransportTypeBluetoothLE) => "bluetooth",
                    Some(kAudioDeviceTransportTypeUSB) => "usb",
                    _ => "other",
                };
                // A CFString that is ours to release.
                let name = get::<*mut NSString>(id, kAudioObjectPropertyName, kAudioObjectPropertyScopeGlobal);
                let name = name.and_then(|n| unsafe { Retained::from_raw(n) }).map(|n| n.to_string()).unwrap_or_default();
                Device { id, kind, name }
            })
            .collect()
    }

    pub fn route(app: &str, target: &str) -> Result<(), BridgeError> {
        let use_output = |id| set(SYSTEM, kAudioHardwarePropertyDefaultOutputDevice, kAudioObjectPropertyScopeGlobal, id);
        let mut before = BEFORE.lock().unwrap_or_else(|e| e.into_inner());
        if target == "default" {
            if let Some((_, id)) = before.take_if(|(who, _)| who == app) {
                use_output(id);
            }
            return Ok(());
        }
        let found = devices().into_iter().find(|d| d.kind == target);
        let found = found.ok_or_else(|| BridgeError::new("unavailable", format!("This Mac has no {target} output")))?;
        let now = output()?;
        if !use_output(found.id) {
            return Err(BridgeError::new("failed", "The output could not be changed"));
        }
        before.get_or_insert((app.into(), now));
        Ok(())
    }
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
mod mac {
    use super::*;

    fn no<T>() -> Result<T, BridgeError> { Err(BridgeError::new("unsupported", "Not available on this platform yet")) }
    pub fn volume() -> Result<f32, BridgeError> { no() }
    pub fn set_volume(_: f32) -> Result<(), BridgeError> { no() }
    pub fn devices() -> Vec<Device> { vec![] }
    pub fn route(_: &str, _: &str) -> Result<(), BridgeError> { no() }
}
