//! The default output through `pactl`, which talks PulseAudio's protocol: PulseAudio and PipeWire both answer it. No
//! library is linked, so a missing `pactl` or server is an error at run time, not a build problem.
use super::{BridgeError, Device};
use crate::modules::alarms::run_program;
use serde_json::Value;
use std::{sync::Mutex, time::Duration};

/// Each call gives up after this long: a stuck server is an error, not a hung worker.
const LIMIT: Duration = Duration::from_secs(5);

/// The app that changed the output, the output it had before, and the output the app set (all by name).
static BEFORE: Mutex<Option<Switch>> = Mutex::new(None);

struct Switch {
    app: String,
    previous: String,
    set: String,
}

/// The output to put back, if the default is still the one the app set. A user who has picked another output since
/// keeps it.
fn restore_to(switch: &Switch, current: &str) -> Option<String> {
    (current == switch.set).then(|| switch.previous.clone())
}

/// What to remember after `app` changed the output from `now` to `set`. After several changes in a row it is still the
/// output the user had; a pick of the user's own in between counts as theirs.
fn switched(before: Option<Switch>, app: &str, now: String, set: String) -> Switch {
    let previous = match before {
        Some(switch) if switch.set == now => switch.previous,
        _ => now,
    };
    Switch { app: app.into(), previous, set }
}

/// Runs `pactl` with these arguments and returns its output. A missing program or server is unavailable, named so the
/// user knows which package to install.
fn pactl(args: &[&str]) -> Result<String, BridgeError> {
    let missing = "pulseaudio-utils is needed for sound: install it (PipeWire desktops have pactl through it too)";
    match run_program("pactl", args, LIMIT) {
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Err(BridgeError::new("unavailable", missing)),
        Err(e) => Err(BridgeError::new("unavailable", format!("pactl: {e}"))),
        Ok(out) if !out.status.success() => {
            let why = String::from_utf8_lossy(&out.stderr).lines().next().unwrap_or("").trim().to_string();
            let message = format!("No PulseAudio or PipeWire server answered; pactl said: {why}. ({missing})");
            Err(BridgeError::new("unavailable", message))
        }
        Ok(out) => Ok(String::from_utf8_lossy(&out.stdout).into_owned()),
    }
}

/// A sink name as pactl gives it: letters, digits and `._-:`, not starting with a dash.
fn valid_sink(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 255
        && !name.starts_with('-')
        && name.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-' | b':'))
}

fn sinks() -> Result<Vec<Value>, BridgeError> {
    let text = pactl(&["--format=json", "list", "sinks"])?;
    serde_json::from_str(&text).map_err(|_| BridgeError::new("failed", "pactl gave an answer that was not JSON"))
}

/// The name of the default output.
fn default_sink() -> Result<String, BridgeError> {
    let name = pactl(&["get-default-sink"])?.trim().to_string();
    if valid_sink(&name) { Ok(name) } else { Err(BridgeError::new("unavailable", "The default output has no name")) }
}

/// The default output's volume in percent, the mean of its channels, capped at 100 as the page's maximum is.
pub fn volume() -> Result<f32, BridgeError> {
    let name = default_sink()?;
    let sink = sinks()?.into_iter().find(|s| s["name"].as_str() == Some(&name));
    let sink = sink.ok_or_else(|| BridgeError::new("unavailable", "The default output is not listed"))?;
    let known = percent(&sink).map(|p| p.min(100.0) / 100.0);
    known.ok_or_else(|| BridgeError::new("unavailable", "The volume is not known"))
}

pub fn set_volume(value: f32) -> Result<(), BridgeError> {
    let name = default_sink()?;
    let percent = format!("{}%", (value * 100.0).round().clamp(0.0, 100.0) as u32);
    pactl(&["set-sink-volume", &name, &percent])?;
    // A volume of 0 is silence, as on the Mac; any other volume is heard again.
    let mute = if value == 0.0 { "1" } else { "0" };
    pactl(&["set-sink-mute", &name, mute])?;
    Ok(())
}

/// The mean of a sink's channels in percent. pactl writes `value_percent` as "37%".
fn percent(sink: &Value) -> Option<f32> {
    let channels = sink["volume"].as_object()?;
    let values: Vec<f32> = channels
        .values()
        .filter_map(|c| c["value_percent"].as_str()?.trim_end_matches('%').trim().parse::<f32>().ok())
        .collect();
    (!values.is_empty()).then(|| values.iter().sum::<f32>() / values.len() as f32)
}

pub fn devices() -> Result<Vec<Device>, BridgeError> {
    Ok(sinks()?
        .iter()
        .filter_map(|sink| {
            let id = u32::try_from(sink["index"].as_u64()?).ok()?;
            let name = sink["description"].as_str()?.to_string();
            Some(Device { id, kind: kind(sink), name })
        })
        .collect())
}

/// The kind of an output, as the contract names them. The bus and the active port say most; the rest is "other".
fn kind(sink: &Value) -> &'static str {
    let props = &sink["properties"];
    let bus = props["device.bus"].as_str().unwrap_or("");
    let form = props["device.form_factor"].as_str().unwrap_or("");
    let active = sink["active_port"].as_str().unwrap_or("");
    let port_type = sink["ports"]
        .as_array()
        .and_then(|ports| ports.iter().find(|p| p["name"].as_str() == Some(active)))
        .and_then(|p| p["type"].as_str())
        .unwrap_or("")
        .to_lowercase();
    match bus {
        "bluetooth" => "bluetooth",
        "usb" => "usb",
        _ if port_type.contains("headphone") || port_type.contains("headset") => "wired",
        _ if matches!(form, "headphone" | "headset" | "headphones" | "hands-free") => "wired",
        _ if port_type.contains("speaker") || active.contains("speaker") || matches!(form, "internal" | "speaker") => {
            "speaker"
        }
        _ => "other",
    }
}

/// Sends call audio to the output of that kind, or back to the user's own default when `target` is `default`. The
/// output the user had is remembered for the app that changed it, and comes back when that app releases it.
pub fn route(app: &str, target: &str) -> Result<(), BridgeError> {
    if target == "default" {
        let taken = {
            let mut before = BEFORE.lock().unwrap_or_else(|e| e.into_inner());
            before.take_if(|switch| switch.app == app)
        };
        if let Some(switch) = taken {
            if let Some(name) = restore_to(&switch, &default_sink()?) {
                pactl(&["set-default-sink", &name])?;
            }
        }
        return Ok(());
    }
    let mut before = BEFORE.lock().unwrap_or_else(|e| e.into_inner());
    let found = devices()?.into_iter().find(|d| d.kind == target);
    let found = found.ok_or_else(|| BridgeError::new("unavailable", format!("This computer has no {target} output")))?;
    let name = sinks()?
        .into_iter()
        .find(|s| u32::try_from(s["index"].as_u64().unwrap_or(u64::MAX)).ok() == Some(found.id))
        .and_then(|s| s["name"].as_str().map(str::to_string))
        .filter(|n| valid_sink(n))
        .ok_or_else(|| BridgeError::new("unavailable", "The output has no name to switch to"))?;
    let now = default_sink()?;
    if name != now {
        pactl(&["set-default-sink", &name])?;
        *before = Some(switched(before.take(), app, now, name));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn sink(bus: &str, active: &str, port_type: &str) -> Value {
        json!({
            "index": 7,
            "name": "alsa_output.x",
            "description": "A sink",
            "volume": { "front-left": { "value": 65536, "value_percent": "40%" },
                        "front-right": { "value": 65536, "value_percent": "60%" } },
            "active_port": active,
            "ports": [{ "name": active, "type": port_type }],
            "properties": { "device.bus": bus }
        })
    }

    #[test]
    fn kinds_come_from_the_bus_and_the_port() {
        assert_eq!(kind(&sink("bluetooth", "headset-output", "Headset")), "bluetooth");
        assert_eq!(kind(&sink("usb", "analog-output", "")), "usb");
        assert_eq!(kind(&sink("pci", "analog-output-headphones", "Headphones")), "wired");
        assert_eq!(kind(&sink("pci", "analog-output-speaker", "Speakers")), "speaker");
        assert_eq!(kind(&sink("pci", "hdmi-output-0", "")), "other");
    }

    #[test]
    fn volume_is_the_mean_of_the_channels() {
        assert_eq!(percent(&sink("pci", "x", "")), Some(50.0));
        assert_eq!(percent(&json!({ "volume": {} })), None);
    }

    #[test]
    fn devices_keep_the_index_as_their_id() {
        let list = [sink("pci", "analog-output-speaker", "Speakers")];
        let found: Vec<Device> = list
            .iter()
            .filter_map(|s| {
                let id = u32::try_from(s["index"].as_u64()?).ok()?;
                Some(Device { id, kind: kind(s), name: "x".into() })
            })
            .collect();
        assert_eq!(found[0].id, 7);
        assert_eq!(found[0].kind, "speaker");
    }

    /// Needs PulseAudio or PipeWire. Reads the outputs and the volume; sets the volume to the value it has, and only
    /// when the output is not muted (setting a volume also sets the mute state, as the Mac does).
    #[test]
    #[ignore = "needs pactl and a sound server; reads the user's outputs"]
    fn live_read_and_set_the_same_volume() {
        let outputs = devices().expect("pactl lists the outputs");
        assert!(!outputs.is_empty());
        let now = volume().expect("the default output's volume");
        let name = default_sink().unwrap();
        let sink = sinks().unwrap().into_iter().find(|s| s["name"].as_str() == Some(&name)).unwrap();
        if sink["mute"].as_bool() == Some(false) {
            let value = (now * 100.0).round();
            set_volume(value / 100.0).expect("the same volume is set");
            let after = volume().unwrap();
            assert!((after * 100.0 - value).abs() <= 1.0, "{after} vs {now}");
        }
    }

    #[test]
    fn the_output_comes_back_only_if_it_is_still_the_one_set() {
        let switch = Switch { app: "a".into(), previous: "old".into(), set: "bt".into() };
        assert_eq!(restore_to(&switch, "bt").as_deref(), Some("old"));
        assert_eq!(restore_to(&switch, "usr-picked"), None);
    }

    #[test]
    fn several_changes_in_a_row_keep_the_users_output() {
        let one = switched(None, "a", "old".into(), "bt".into());
        let two = switched(Some(one), "a", "bt".into(), "usb".into());
        assert_eq!(restore_to(&two, "usb").as_deref(), Some("old"));
        let after_own_pick = switched(Some(two), "a", "picked".into(), "bt".into());
        assert_eq!(restore_to(&after_own_pick, "bt").as_deref(), Some("picked"));
    }

    #[test]
    fn sink_names_are_checked() {
        assert!(valid_sink("alsa_output.pci-0000_00_1f.3.analog-stereo"));
        for bad in ["", "-x", "a b", "a;rm", "a/b", &"a".repeat(256)] {
            assert!(!valid_sink(bad), "{bad}");
        }
    }
}
