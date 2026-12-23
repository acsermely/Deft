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
        "system.stats" => stats(),
        "device.id" => Ok(json!(device_id(&secret(call.store.dir())?, &call.app.origin))),
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

/// HMAC-SHA256 of the origin under this computer's secret, as 32 hex characters: the same id each time for one origin,
/// and one that no other origin can work out.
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

/// In a private file and not the system keyring: each web app runs as a process of its own, and a keyring would ask
/// for each of them.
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

#[cfg(target_os = "macos")]
fn stats() -> Outcome {
    mac::stats()
}

#[cfg(target_os = "linux")]
fn stats() -> Outcome {
    Ok(linux::stats())
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
fn stats() -> Outcome {
    Err(BridgeError::new("unsupported", "system.stats is not available on this system"))
}

/// Linux: /proc/meminfo, the home folder's file system, and the first battery in /sys/class/power_supply. Each file
/// that is missing reads as zero or null; a machine without a battery reports no battery figures, as a Mac does.
#[cfg(target_os = "linux")]
mod linux {
    use serde_json::{json, Value};
    use std::{fs, mem, os::unix::ffi::OsStrExt, path::{Path, PathBuf}};

    /// Under this share of memory free (and reclaimable) the system is short on memory.
    const LOW_PERCENT: u64 = 5;

    pub fn stats() -> Value {
        let (total, available) = memory(&fs::read_to_string("/proc/meminfo").unwrap_or_default());
        let low = total > 0 && available.saturating_mul(100) < total.saturating_mul(LOW_PERCENT);
        let (disk_total, disk_free) = storage(&home());
        json!({
            "memory": { "total": total, "available": available, "low": low },
            // Linux has no thermal state to read here, so it is reported as unknown rather than guessed.
            "thermal": { "status": "unknown", "headroom": null },
            "battery": battery_json(&battery_reading(Path::new("/sys/class/power_supply"))),
            "storage": { "total": disk_total, "free": disk_free },
        })
    }

    fn home() -> PathBuf {
        std::env::var_os("HOME").map(PathBuf::from).unwrap_or_else(|| PathBuf::from("/"))
    }

    /// `MemTotal` and `MemAvailable` from /proc/meminfo (kB), in bytes. Missing lines read as zero.
    fn memory(text: &str) -> (u64, u64) {
        let field = |name: &str| {
            let kib = text.lines().find_map(|line| {
                let rest = line.strip_prefix(name)?.strip_prefix(':')?;
                rest.split_whitespace().next()?.parse::<u64>().ok()
            });
            kib.unwrap_or(0).saturating_mul(1024)
        };
        (field("MemTotal"), field("MemAvailable"))
    }

    /// Total and free bytes of the file system that holds `path`; zero when it cannot be read.
    fn storage(path: &Path) -> (u64, u64) {
        let Ok(name) = std::ffi::CString::new(path.as_os_str().as_bytes()) else { return (0, 0) };
        let mut disk: libc::statvfs = unsafe { mem::zeroed() };
        if unsafe { libc::statvfs(name.as_ptr(), &mut disk) } != 0 {
            return (0, 0);
        }
        let unit = disk.f_frsize as u64;
        (disk.f_blocks as u64 * unit, disk.f_bavail as u64 * unit)
    }

    /// What one battery's sysfs files say. None where a file is missing.
    #[derive(Default, Debug, PartialEq)]
    struct Reading {
        level: Option<i64>,
        status: Option<String>,
        /// Tenths of a degree Celsius, as sysfs gives it.
        temp: Option<i64>,
        /// Microamperes, as sysfs gives it.
        current: Option<i64>,
    }

    fn battery_reading(root: &Path) -> Reading {
        let Ok(entries) = fs::read_dir(root) else { return Reading::default() };
        let mut dirs: Vec<PathBuf> = entries.flatten().map(|e| e.path()).collect();
        dirs.sort();
        for dir in dirs {
            // "Device" is the battery of something connected, such as a wireless mouse.
            let accessory = read(&dir.join("scope")).as_deref() == Some("Device");
            if accessory || read(&dir.join("type")).as_deref() != Some("Battery") {
                continue;
            }
            return Reading {
                level: read(&dir.join("capacity")).and_then(|v| v.parse().ok()),
                status: read(&dir.join("status")),
                temp: read(&dir.join("temp")).and_then(|v| v.parse().ok()),
                current: read(&dir.join("current_now")).and_then(|v| v.parse().ok()),
            };
        }
        Reading::default()
    }

    fn read(path: &Path) -> Option<String> {
        fs::read_to_string(path).ok().map(|text| text.trim().to_string())
    }

    /// The battery fields in the shape `system.stats` gives on macOS. A discharging battery reports a negative
    /// current; drivers that report it signed are taken as they give it.
    fn battery_json(reading: &Reading) -> Value {
        let status = reading.status.as_deref();
        let charging = matches!(status, Some("Charging" | "Full"));
        let current_ma = reading.current.map(|microamps| {
            let milliamps = microamps / 1000;
            if status == Some("Discharging") { -milliamps.abs() } else { milliamps }
        });
        json!({
            "level": reading.level.map(|level| level.clamp(0, 100)),
            "charging": charging,
            "tempC": reading.temp.map(|tenths| tenths as f64 / 10.0),
            "currentMa": current_ma,
        })
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn memory_from_meminfo_text() {
            let text = "MemTotal:       16318464 kB\nMemFree:          412000 kB\nMemAvailable:    8123456 kB\n";
            assert_eq!(memory(text), (16318464 * 1024, 8123456 * 1024));
            assert_eq!(memory("MemFree: 1 kB\n"), (0, 0));
        }

        #[test]
        fn a_discharging_battery_has_a_negative_current() {
            let reading = Reading {
                level: Some(80),
                status: Some("Discharging".into()),
                temp: Some(312),
                current: Some(-1_500_000),
            };
            let shown = json!({ "level": 80, "charging": false, "tempC": 31.2, "currentMa": -1500 });
            assert_eq!(battery_json(&reading), shown);
            let reading = Reading { status: Some("Discharging".into()), current: Some(900_000), ..Default::default() };
            assert_eq!(battery_json(&reading)["currentMa"], json!(-900));
        }

        #[test]
        fn charging_and_full_count_as_charging() {
            for status in ["Charging", "Full"] {
                let reading = Reading { status: Some(status.into()), current: Some(2_000_000), ..Default::default() };
                assert_eq!(battery_json(&reading)["charging"], json!(true));
                assert_eq!(battery_json(&reading)["currentMa"], json!(2000));
            }
        }

        #[test]
        fn a_machine_without_a_battery_has_nulls() {
            let dir = tempfile::tempdir().unwrap();
            let mac_power = dir.path().join("AC");
            fs::create_dir(&mac_power).unwrap();
            fs::write(mac_power.join("type"), "Mains\n").unwrap();
            let reading = battery_reading(dir.path());
            assert_eq!(reading, Reading::default());
            assert_eq!(
                battery_json(&reading),
                json!({ "level": null, "charging": false, "tempC": null, "currentMa": null })
            );
        }

        #[test]
        fn the_battery_files_are_read() {
            let dir = tempfile::tempdir().unwrap();
            let bat = dir.path().join("BAT0");
            fs::create_dir(&bat).unwrap();
            let files = [
                ("type", "Battery"),
                ("capacity", "57"),
                ("status", "Charging"),
                ("temp", "298"),
                ("current_now", "1200000"),
            ];
            for (file, text) in files {
                fs::write(bat.join(file), format!("{text}\n")).unwrap();
            }
            let reading = battery_reading(dir.path());
            assert_eq!(reading.level, Some(57));
            assert_eq!(reading.temp, Some(298));
            assert_eq!(reading.status.as_deref(), Some("Charging"));
        }

        #[test]
        fn the_home_folder_has_storage() {
            let (total, free) = storage(&home());
            assert!(total > 0 && free <= total);
        }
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
