//! wifi.*: the networks around and the current one, through CoreWLAN (macOS) or NetworkManager and iwd (Linux).
use super::{confirm_change, holds, invalid, location, text, Call};
use crate::types::{BridgeError, Outcome};
use serde_json::Value;
#[cfg(not(target_os = "linux"))]
use mac as platform;
#[cfg(target_os = "linux")]
use linux as platform;
#[cfg(target_os = "linux")]
mod linux;

pub fn invoke(call: &Call) -> Outcome {
    match call.method {
        "wifi.scan" | "wifi.info" => {
            // Networks tell where the Mac is, so both macOS and Barebone want the location for them.
            if !holds(call, "location") {
                return Err(BridgeError::new("not_granted", "location"));
            }
            location::allowed(call)?;
            if call.method == "wifi.scan" { platform::scan() } else { platform::info() }
        }
        "wifi.openPanel" => platform::open_panel(),
        "wifi.suggest" => {
            let ssid = text(call.args, "ssid")?;
            if !(1..=32).contains(&ssid.len()) {
                return Err(invalid("ssid must be 1 to 32 bytes"));
            }
            let password = call.args.get("passphrase").and_then(Value::as_str);
            if password.is_some_and(|p| !(8..=63).contains(&p.len()) || !p.bytes().all(|b| (0x20..=0x7e).contains(&b))) {
                return Err(invalid("passphrase must be 8 to 63 printable characters"));
            }
            confirm_change(call, &format!("Join the Wi-Fi network “{ssid}”?"), "Join")?;
            platform::join(ssid, password)
        }
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

/// The centre frequency in MHz of a channel in the band starting at 2, 5 or 6 GHz.
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
fn frequency(band: u8, channel: i64) -> i64 {
    match (band, channel) {
        (2, 14) => 2484,
        (2, _) => 2407 + 5 * channel,
        (5, _) => 5000 + 5 * channel,
        _ => 5950 + 5 * channel,
    }
}

#[cfg(target_os = "macos")]
mod mac {
    use super::*;
    use objc2::rc::Retained;
    use objc2_core_wlan::*;
    use objc2_foundation::{NSData, NSString};
    use serde_json::json;

    fn interface() -> Result<Retained<CWInterface>, BridgeError> {
        unsafe { CWWiFiClient::sharedWiFiClient().interface() }
            .filter(|i| unsafe { i.powerOn() })
            .ok_or_else(|| BridgeError::new("unavailable", "Wi-Fi is off or missing on this Mac"))
    }

    /// As on Android; the strongest name first, since a network can support several.
    fn security(network: &CWNetwork) -> &'static str {
        let is = |kind| unsafe { network.supportsSecurity(kind) };
        if [CWSecurity::WPAEnterprise, CWSecurity::WPAEnterpriseMixed, CWSecurity::WPA2Enterprise, CWSecurity::WPA3Enterprise]
            .into_iter().any(is)
        {
            "enterprise"
        } else if is(CWSecurity::WPA3Transition) || (is(CWSecurity::WPA3Personal) && is(CWSecurity::WPA2Personal)) {
            "wpa2-wpa3"
        } else if is(CWSecurity::WPA3Personal) {
            "wpa3"
        } else if is(CWSecurity::OWE) || is(CWSecurity::OWETransition) {
            "owe"
        } else if is(CWSecurity::WPA2Personal) || is(CWSecurity::WPAPersonalMixed) {
            "wpa2"
        } else if is(CWSecurity::WPAPersonal) {
            "wpa"
        } else if is(CWSecurity::WEP) || is(CWSecurity::DynamicWEP) {
            "wep"
        } else {
            "open"
        }
    }

    /// The Wi-Fi panel of macOS.
    pub fn open_panel() -> Outcome {
        let page = "x-apple.systempreferences:com.apple.wifi-settings-extension";
        std::process::Command::new("open").arg(page).status().ok().filter(|s| s.success())
            .map(|_| Value::Null)
            .ok_or_else(|| BridgeError::new("unavailable", "The Wi-Fi settings did not open"))
    }

    pub fn scan() -> Outcome {
        let interface = interface()?;
        let (fresh, found) = match unsafe { interface.scanForNetworksWithSSID_error(None) } {
            Ok(found) => (true, Some(found)),
            // Too many scans in a row: the ones macOS still knows.
            Err(_) => (false, unsafe { interface.cachedScanResults() }),
        };
        let mut rows: Vec<(i64, Value)> = Vec::new();
        for network in found.iter().flat_map(|all| all.iter()) {
            unsafe {
                let level = network.rssiValue() as i64;
                let channel = network.wlanChannel();
                let band = channel.as_ref().and_then(|c| match c.channelBand() {
                    CWChannelBand::Band2GHz => Some((2, "2.4 GHz")),
                    CWChannelBand::Band5GHz => Some((5, "5 GHz")),
                    CWChannelBand::Band6GHz => Some((6, "6 GHz")),
                    _ => None,
                });
                rows.push((level, json!({
                    "ssid": network.ssid().map(|s| s.to_string()).filter(|s| !s.is_empty()),
                    "bssid": network.bssid().map(|s| s.to_string()),
                    "level": level,
                    "frequency": band.zip(channel).map(|(b, c)| frequency(b.0, c.channelNumber() as i64)),
                    "band": band.map(|b| b.1),
                    "security": security(&network),
                })));
            }
        }
        rows.sort_by_key(|r| -r.0);
        Ok(json!({ "fresh": fresh, "networks": rows.into_iter().map(|r| r.1).collect::<Vec<_>>() }))
    }

    pub fn info() -> Outcome {
        let interface = interface()?;
        unsafe {
            Ok(json!({
                "ssid": interface.ssid().map(|s| s.to_string()),
                "bssid": interface.bssid().map(|s| s.to_string()),
                "rssi": interface.rssiValue(),
                "linkSpeed": interface.transmitRate().round() as i64,
            }))
        }
    }

    /// macOS has no list of suggestions: it joins the network now, which has to be in range.
    pub fn join(ssid: &str, password: Option<&str>) -> Outcome {
        let interface = interface()?;
        let failed = |e: Retained<objc2_foundation::NSError>| BridgeError::new("failed", e.localizedDescription().to_string());
        let name = NSData::with_bytes(ssid.as_bytes());
        let found = unsafe { interface.scanForNetworksWithSSID_error(Some(&name)) }.map_err(failed)?;
        let network = found.anyObject().ok_or_else(|| BridgeError::new("unavailable", "That network is not in range"))?;
        let password = password.map(NSString::from_str);
        unsafe { interface.associateToNetwork_password_error(&network, password.as_deref()) }.map_err(failed)?;
        Ok(json!({ "status": "added" }))
    }
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
mod mac {
    use super::*;

    fn no() -> Outcome { Err(BridgeError::new("unsupported", "Wi-Fi is not available on this platform yet")) }
    pub fn open_panel() -> Outcome { no() }
    pub fn scan() -> Outcome { no() }
    pub fn info() -> Outcome { no() }
    pub fn join(_: &str, _: Option<&str>) -> Outcome { no() }
}

#[cfg(test)]
mod tests {
    #[test]
    fn frequencies() {
        let of = |b, c| super::frequency(b, c);
        assert_eq!([of(2, 1), of(2, 14), of(5, 36), of(6, 5)], [2412, 2484, 5180, 5975]);
    }
}
