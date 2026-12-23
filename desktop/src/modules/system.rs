//! system.stats and device.id.
use super::{Call, Rate};
use crate::{store, types::{BridgeError, Outcome}};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::{path::Path, sync::Mutex, time::Duration};

static STATS: Rate = Rate::new(1, Duration::from_secs(1));

pub fn invoke(call: &Call) -> Outcome {
    match call.method {
        "system.stats" if !STATS.take(&call.app.id) => {
            Err(BridgeError::new("rate_limited", "At most one system.stats call a second"))
        }
        "system.stats" => mac::stats(),
        "device.id" => Ok(json!(device_id(&secret(call.store.dir())?, &call.app.origin))),
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

/// HMAC-SHA256 of the origin under this Mac's secret, as 32 hex characters: the same id each time for one origin, and
/// one that no other origin can work out.
fn device_id(secret: &[u8; 32], origin: &str) -> String {
    let pad = |byte: u8| {
        let mut block = [byte; 64];
        block.iter_mut().zip(secret).for_each(|(b, s)| *b ^= s);
        block
    };
    let inner = Sha256::new().chain_update(pad(0x36)).chain_update(origin).finalize();
    let mac = Sha256::new().chain_update(pad(0x5c)).chain_update(inner).finalize();
    mac[..16].iter().map(|b| format!("{b:02x}")).collect()
}

/// In a private file and not the Keychain: each web app is its own Mac app, so the Keychain would ask for each of them.
fn secret(dir: &Path) -> Result<[u8; 32], BridgeError> {
    static TURN: Mutex<()> = Mutex::new(());
    let _turn = TURN.lock().unwrap_or_else(|e| e.into_inner());
    let failed = |e: String| BridgeError::new("failed", e);
    let path = dir.join("device.key");
    let read = || std::fs::read(&path).ok().and_then(|b| <[u8; 32]>::try_from(b).ok());
    if let Some(have) = read() {
        return Ok(have);
    }
    // Two web apps may both be first: the lock makes the second one read what the first one wrote.
    let lock = std::fs::File::create(dir.join("device.lock")).map_err(|e| failed(e.to_string()))?;
    lock.lock().map_err(|e| failed(e.to_string()))?;
    if let Some(have) = read() {
        return Ok(have);
    }
    let mut fresh = [0u8; 32];
    getrandom::fill(&mut fresh).map_err(|_| failed("No random numbers".into()))?;
    store::write_private(&path, &fresh).map_err(failed)?;
    Ok(fresh)
}

#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
/// `"Key" = value` from `ioreg` text. Numbers that ioreg prints unsigned may be negative.
fn field(text: &str, key: &str) -> Option<i64> {
    let start = format!("\"{key}\" = ");
    let value = text.lines().find_map(|l| l.trim_start_matches([' ', '|']).strip_prefix(start.as_str()))?.trim();
    match value {
        "Yes" => Some(1),
        "No" => Some(0),
        _ => value.parse::<u64>().map(|v| v as i64).or_else(|_| value.parse()).ok(),
    }
}

#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
/// A Mac without a battery has no fields: level, temperature and current are null and it is not charging.
fn battery(text: &str) -> Value {
    let level = match (field(text, "CurrentCapacity"), field(text, "MaxCapacity")) {
        (Some(now), Some(max)) if max > 0 => Some((now * 100 / max).clamp(0, 100)),
        _ => None,
    };
    let charging = field(text, "IsCharging") == Some(1) || field(text, "FullyCharged") == Some(1);
    json!({
        "level": level,
        "charging": charging,
        "tempC": field(text, "Temperature").map(|t| t as f64 / 100.0),
        "currentMa": field(text, "Amperage"),
    })
}

#[cfg(target_os = "macos")]
mod mac {
    use crate::types::Outcome;
    use objc2_foundation::{NSProcessInfo, NSProcessInfoThermalState};
    use serde_json::json;
    use std::{ffi::CStr, mem, process::Command};

    fn sysctl<T: Copy>(name: &CStr) -> Option<T> {
        unsafe {
            let mut out: T = mem::zeroed();
            let mut size = mem::size_of::<T>();
            let ok = libc::sysctlbyname(name.as_ptr(), (&raw mut out).cast(), &mut size, std::ptr::null_mut(), 0);
            (ok == 0 && size == mem::size_of::<T>()).then_some(out)
        }
    }

    /// Memory that can be used without swapping: free, inactive and purgeable pages.
    #[allow(deprecated)]
    fn available() -> u64 {
        unsafe {
            let mut vm: libc::vm_statistics64 = mem::zeroed();
            let mut count = (mem::size_of_val(&vm) / mem::size_of::<libc::integer_t>()) as u32;
            let info = (&raw mut vm).cast();
            if libc::host_statistics64(libc::mach_host_self(), libc::HOST_VM_INFO64, info, &mut count) != 0 {
                return 0;
            }
            let pages = vm.free_count as u64 + vm.inactive_count as u64 + vm.purgeable_count as u64;
            pages * libc::sysconf(libc::_SC_PAGESIZE) as u64
        }
    }

    pub fn stats() -> Outcome {
        let thermal = match NSProcessInfo::processInfo().thermalState() {
            NSProcessInfoThermalState::Nominal => "none",
            NSProcessInfoThermalState::Fair => "light",
            NSProcessInfoThermalState::Serious => "severe",
            NSProcessInfoThermalState::Critical => "critical",
            _ => "unknown",
        };
        let ioreg = Command::new("/usr/sbin/ioreg").args(["-r", "-n", "AppleSmartBattery", "-w", "0"]).output();
        let ioreg = ioreg.map(|o| String::from_utf8_lossy(&o.stdout).into_owned()).unwrap_or_default();
        let mut disk: libc::statvfs = unsafe { mem::zeroed() };
        let blocks = unsafe { libc::statvfs(c"/System/Volumes/Data".as_ptr(), &mut disk) } == 0;
        let bytes = |n: libc::fsblkcnt_t| if blocks { n as u64 * disk.f_frsize as u64 } else { 0 };
        Ok(json!({
            "memory": {
                "total": sysctl::<u64>(c"hw.memsize").unwrap_or(0),
                "available": available(),
                // 1 is normal, 2 a warning, 4 critical.
                "low": sysctl::<i32>(c"kern.memorystatus_vm_pressure_level").unwrap_or(1) > 1,
            },
            "thermal": { "status": thermal, "headroom": null },
            "battery": super::battery(&ioreg),
            "storage": { "total": bytes(disk.f_blocks), "free": bytes(disk.f_bavail) },
        }))
    }
}

#[cfg(not(target_os = "macos"))]
mod mac {
    use crate::types::{BridgeError, Outcome};

    pub fn stats() -> Outcome {
        Err(BridgeError::new("unsupported", "system.stats is only on macOS in this build"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn device_ids_differ_by_origin_and_stay() {
        let dir = tempfile::tempdir().unwrap();
        let key = secret(dir.path()).unwrap();
        assert_eq!(secret(dir.path()).unwrap(), key);
        assert_eq!(device_id(&key, "https://a.example").len(), 32);
        assert_ne!(device_id(&key, "https://a.example"), device_id(&key, "https://b.example"));
        // From `openssl dgst -sha256 -mac HMAC` with a key of zeros.
        assert_eq!(device_id(&[0; 32], "https://a.example"), "91f195430945a72101aa58d25b938bfd");
    }

    #[test]
    fn battery_fields() {
        let text = "  | \"CurrentCapacity\" = 80\n  | \"MaxCapacity\" = 100\n  | \"IsCharging\" = No\n  | \"Temperature\" = 3012\n  | \"Amperage\" = 18446744073709551516\n";
        assert_eq!(battery(text), json!({ "level": 80, "charging": false, "tempC": 30.12, "currentMa": -100 }));
        assert_eq!(battery("")["level"], Value::Null);
    }

    #[cfg(target_os = "macos")]
    #[test]
    fn stats_of_this_mac() {
        let s = mac::stats().unwrap();
        assert!(s["memory"]["total"].as_u64() > s["memory"]["available"].as_u64());
        assert!(s["memory"]["available"].as_u64() > Some(0) && s["storage"]["free"].as_u64() > Some(0));
    }
}
