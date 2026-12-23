//! apps.list, icon and launch: the Mac's own apps, `package` being the bundle id. apps.webInstalled: which of the websites a page names are installed here (the Store's Open buttons).
use super::{text, Call};
use crate::types::{App, BridgeError, Outcome};
use serde_json::json;

/// A store page's worth, as on Android.
const MAX_ORIGINS: usize = 200;

pub fn invoke(call: &Call, installed: &[App]) -> Outcome {
    match call.method {
        "apps.webInstalled" => {}
        "apps.list" => return Ok(mac::list()),
        "apps.icon" => return mac::icon(text(call.args, "package")?),
        "apps.launch" => return mac::launch(text(call.args, "package")?),
        _ => return Err(BridgeError::new("unsupported", format!("No apps method {}", call.method))),
    }
    let asked: Option<Vec<&str>> =
        call.args.get("origins").and_then(|v| v.as_array()).and_then(|list| list.iter().map(|v| v.as_str()).collect());
    let asked = asked.ok_or_else(|| BridgeError::new("invalid_args", "origins must be strings"))?;
    if asked.len() > MAX_ORIGINS {
        return Err(BridgeError::new("invalid_args", "origins has too many items"));
    }
    Ok(json!(matching(&asked, installed)))
}

/// The asked origins that are installed, as given. Only https counts, so apps on this machine stay hidden.
fn matching<'a>(asked: &[&'a str], installed: &[App]) -> Vec<&'a str> {
    let have = |asked: &str| {
        url::Url::parse(asked).is_ok_and(|u| {
            u.scheme() == "https" && installed.iter().any(|app| app.origin == u.origin().ascii_serialization())
        })
    };
    asked.iter().copied().filter(|a| have(a)).collect()
}

/// A bundle id. It goes to `open` and to macOS, so nothing else passes.
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
fn valid(package: &str) -> bool {
    (3..=255).contains(&package.len())
        && !package.starts_with('-')
        && package.contains('.')
        && package.bytes().all(|b| b.is_ascii_alphanumeric() || b".-_".contains(&b))
}

#[cfg(target_os = "macos")]
mod mac {
    use super::*;
    use crate::modules::{invalid, wire};
    use objc2::{rc::Retained, runtime::AnyObject};
    use objc2_app_kit::{NSBitmapImageFileType, NSBitmapImageRep, NSWorkspace};
    use objc2_foundation::{NSBundle, NSDictionary, NSFileManager, NSPoint, NSRect, NSSize, NSString, NSURL};
    use serde_json::Value;
    use std::{collections::BTreeMap, path::{Path, PathBuf}};

    /// Barebone and its web apps: those are apps.web's.
    const OURS: &str = "app.barebone.";
    const ICON: f64 = 96.0;

    pub fn list() -> Value {
        let home = std::env::var_os("HOME").map(PathBuf::from).unwrap_or_default().join("Applications");
        let system = Path::new("/System");
        let folders = ["/Applications", "/Applications/Utilities", "/System/Applications", "/System/Applications/Utilities"];
        let mut found = BTreeMap::new();
        for folder in folders.iter().map(PathBuf::from).chain([home]) {
            let entries = std::fs::read_dir(folder).into_iter().flatten().flatten();
            for path in entries.map(|e| e.path()).filter(|p| p.extension().is_some_and(|e| e == "app")) {
                let name = NSString::from_str(&path.to_string_lossy());
                let id = NSBundle::bundleWithPath(&name).and_then(|b| b.bundleIdentifier()).map(|id| id.to_string());
                if let Some(id) = id.filter(|id| !id.starts_with(OURS)) {
                    let label = NSFileManager::defaultManager().displayNameAtPath(&name).to_string();
                    let label = label.strip_suffix(".app").unwrap_or(&label).to_string();
                    found.entry(id).or_insert((label, path.starts_with(system)));
                }
            }
        }
        let mut rows: Vec<_> = found.into_iter().collect();
        rows.sort_by_cached_key(|(_, (label, _))| label.to_lowercase());
        rows.into_iter().map(|(id, (label, system))| json!({ "package": id, "label": label, "system": system })).collect()
    }

    fn find(package: &str) -> Result<Retained<NSURL>, BridgeError> {
        if !valid(package) {
            return Err(invalid("package must be an app's bundle id"));
        }
        if package.starts_with(OURS) {
            return Err(BridgeError::new("failed", "That is Barebone"));
        }
        NSWorkspace::sharedWorkspace()
            .URLForApplicationWithBundleIdentifier(&NSString::from_str(package))
            .ok_or_else(|| BridgeError::new("unavailable", "No app with that package on this Mac"))
    }

    pub fn icon(package: &str) -> Outcome {
        let failed = || BridgeError::new("failed", "The icon could not be read");
        let path = find(package)?.path().ok_or_else(failed)?;
        let image = NSWorkspace::sharedWorkspace().iconForFile(&path);
        let mut frame = NSRect::new(NSPoint::new(0.0, 0.0), NSSize::new(ICON, ICON));
        let png = unsafe {
            let drawn = image.CGImageForProposedRect_context_hints(&mut frame, None, None).ok_or_else(failed)?;
            let bitmap = NSBitmapImageRep::initWithCGImage(<NSBitmapImageRep as objc2::AnyThread>::alloc(), &drawn);
            let none = NSDictionary::<NSString, AnyObject>::new();
            bitmap.representationUsingType_properties(NSBitmapImageFileType::PNG, &none).ok_or_else(failed)?
        };
        Ok(wire(&png.to_vec()))
    }

    pub fn launch(package: &str) -> Outcome {
        find(package)?;
        let opened = std::process::Command::new("/usr/bin/open").args(["-b", package]).status();
        match opened {
            Ok(status) if status.success() => Ok(Value::Null),
            _ => Err(BridgeError::new("unavailable", "That app cannot be opened")),
        }
    }
}

#[cfg(not(target_os = "macos"))]
mod mac {
    use super::*;

    const NO: &str = "Only on macOS in this build";
    pub fn list() -> serde_json::Value { json!([]) }
    pub fn icon(_: &str) -> Outcome { Err(BridgeError::new("unsupported", NO)) }
    pub fn launch(_: &str) -> Outcome { Err(BridgeError::new("unsupported", NO)) }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_named_https_apps_are_reported() {
        let app = |origin: &str| App {
            id: String::new(),
            name: String::new(),
            start_url: String::new(),
            scope: String::new(),
            origin: origin.into(),
            capabilities: vec![],
        };
        let installed = [app("https://a.example"), app("http://localhost:1"), app("https://hidden.example")];
        let asked = ["https://a.example", "https://b.example", "http://localhost:1", "nonsense"];
        assert_eq!(matching(&asked, &installed), ["https://a.example"]);
    }

    #[test]
    fn packages_are_bundle_ids_only() {
        assert!(valid("com.apple.TextEdit"));
        for bad in ["", "TextEdit", "-a.b", "a.b/../c", "a.b c", "/x.app"] {
            assert!(!valid(bad), "{bad}");
        }
    }

    #[cfg(target_os = "macos")]
    #[test]
    fn the_macs_apps() {
        let all = mac::list();
        let one = all.as_array().unwrap().iter().find(|a| a["package"] == "com.apple.TextEdit").expect("TextEdit");
        assert_eq!(one["system"], true);
        assert!(!all.to_string().contains("app.barebone."));
        let png = mac::icon("com.apple.TextEdit").unwrap();
        assert!(png["$bytes"].as_str().unwrap().starts_with("iVBOR"));
        assert_eq!(mac::icon("no.such.app").unwrap_err().code, "unavailable");
    }
}
