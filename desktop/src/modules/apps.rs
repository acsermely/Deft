//! apps.list, icon and launch: the system's apps; `package` is the bundle id on macOS, the desktop id on Linux.
//! apps.webInstalled: which of the websites a page names are installed here (the Store's Open buttons).
use super::{text, Call};
use crate::types::{App, BridgeError, Outcome};
use serde_json::json;

/// A store page's worth, as on Android.
const MAX_ORIGINS: usize = 200;

pub fn invoke(call: &Call, installed: &[App]) -> Outcome {
    match call.method {
        "apps.webInstalled" => {}
        "apps.list" => return list(),
        "apps.icon" => return icon(call, text(call.args, "package")?),
        "apps.launch" => return launch(text(call.args, "package")?),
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
#[cfg(target_os = "macos")]
fn valid(package: &str) -> bool {
    (3..=255).contains(&package.len())
        && !package.starts_with('-')
        && package.contains('.')
        && package.bytes().all(|b| b.is_ascii_alphanumeric() || b".-_".contains(&b))
}

/// A desktop id such as `firefox` or `org.gnome.Calculator`. Only these characters reach GIO, so no path, option or
/// shell word can get in; dots are optional because many desktop ids have none.
#[cfg(target_os = "linux")]
fn valid(package: &str) -> bool {
    (1..=255).contains(&package.len())
        && !package.starts_with(['-', '.'])
        && package.bytes().all(|b| b.is_ascii_alphanumeric() || b".-_".contains(&b))
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
#[allow(dead_code)]
fn valid(_package: &str) -> bool {
    false
}

#[cfg(target_os = "macos")]
fn list() -> Outcome {
    Ok(mac::list())
}

#[cfg(target_os = "macos")]
fn icon(_call: &Call, package: &str) -> Outcome {
    mac::icon(package)
}

#[cfg(target_os = "macos")]
fn launch(package: &str) -> Outcome {
    mac::launch(package)
}

#[cfg(target_os = "linux")]
use linux::{icon, launch, list};

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
fn list() -> Outcome {
    Ok(json!([]))
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
fn icon(_call: &Call, _package: &str) -> Outcome {
    Err(BridgeError::new("unsupported", "Apps are not available on this system"))
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
fn launch(_package: &str) -> Outcome {
    Err(BridgeError::new("unsupported", "Apps are not available on this system"))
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
        rows.into_iter()
            .map(|(id, (label, system))| json!({ "package": id, "label": label, "system": system }))
            .collect()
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

/// Linux: desktop entries through GIO's app list. Icons are drawn by the GTK icon theme, which only the main thread may
/// call. The GIO bindings here have no desktop-entry type, so the desktop file's place is found from the XDG folders.
#[cfg(target_os = "linux")]
mod linux {
    use super::*;
    use crate::modules::{invalid, wire};
    use gtk::{gio, prelude::*};
    use serde_json::Value;
    use std::{collections::BTreeMap, path::{Path, PathBuf}, sync::mpsc, time::Duration};

    /// Barebone and its web apps: those are apps.web's, not the page's to start.
    const OURS: &str = "app.barebone.";
    const ICON: i32 = 96;
    /// The main thread may be busy with windows; a longer wait is reported as an error rather than hung on.
    const WAIT: Duration = Duration::from_secs(10);

    /// The entry of an app the page may open or draw: installed, shown in menus, and not Barebone's own.
    fn entry(package: &str) -> Result<gio::AppInfo, BridgeError> {
        if !valid(package) {
            return Err(invalid("package must be an app's desktop id"));
        }
        if package.starts_with(OURS) {
            return Err(BridgeError::new("failed", "That is Barebone"));
        }
        let id = format!("{package}.desktop");
        gio::AppInfo::all()
            .into_iter()
            .find(|info| info.id().as_deref() == Some(id.as_str()) && info.should_show())
            .ok_or_else(|| BridgeError::new("unavailable", "No app with that package on this computer"))
    }

    pub fn list() -> Outcome {
        let mut found = BTreeMap::new();
        for info in gio::AppInfo::all() {
            let Some(id) = info.id() else { continue };
            let Some(package) = id.strip_suffix(".desktop") else { continue };
            // Hidden and NoDisplay entries are not apps a person starts; they are left out, as on the Mac.
            if !info.should_show() || package.starts_with(OURS) || !valid(package) {
                continue;
            }
            let label = info.display_name().to_string();
            let system = under_usr(&id, &data_dirs());
            found.entry(package.to_string()).or_insert((label, system));
        }
        let mut rows: Vec<_> = found.into_iter().collect();
        rows.sort_by_cached_key(|(_, (label, _))| label.to_lowercase());
        Ok(rows
            .into_iter()
            .map(|(id, (label, system))| json!({ "package": id, "label": label, "system": system }))
            .collect())
    }

    /// The XDG data folders in the order GIO reads them: the user's first, then the system's.
    fn data_dirs() -> Vec<PathBuf> {
        let home = std::env::var_os("HOME").map(PathBuf::from);
        let user = std::env::var_os("XDG_DATA_HOME")
            .map(PathBuf::from)
            .filter(|dir| dir.is_absolute())
            .or_else(|| home.map(|home| home.join(".local/share")));
        let system = std::env::var("XDG_DATA_DIRS").unwrap_or_else(|_| "/usr/local/share:/usr/share".into());
        user.into_iter().chain(system.split(':').filter(|d| !d.is_empty()).map(PathBuf::from)).collect()
    }

    /// Whether the desktop file that GIO reads for `id` is under /usr: the first folder that has it wins.
    fn under_usr(id: &str, dirs: &[PathBuf]) -> bool {
        first_with(id, dirs).is_some_and(|dir| dir.starts_with(Path::new("/usr")))
    }

    fn first_with<'a>(id: &str, dirs: &'a [PathBuf]) -> Option<&'a PathBuf> {
        dirs.iter().find(|dir| dir.join("applications").join(id).is_file())
    }

    /// GIO's desktop-entry lookup by id. The Rust bindings here do not wrap it, but libgio is already linked, so it is
    /// declared directly; it returns a new reference, which `from_glib_full` takes over.
    mod desktop_entry {
        use gtk::{gio, glib::translate::from_glib_full};
        use std::ffi::{c_char, CString};

        unsafe extern "C" {
            fn g_desktop_app_info_new(desktop_id: *const c_char) -> *mut gio::ffi::GAppInfo;
        }

        /// The installed app with this desktop id, such as `org.gnome.Calculator.desktop`, or None.
        pub fn by_id(id: &str) -> Option<gio::AppInfo> {
            let id = CString::new(id).ok()?;
            // SAFETY: the id is a valid C string for the call; a null result is handled below.
            let raw = unsafe { g_desktop_app_info_new(id.as_ptr()) };
            // SAFETY: a non-null result is a new reference to an AppInfo, as the call's documentation says.
            (!raw.is_null()).then(|| unsafe { from_glib_full(raw) })
        }
    }

    pub fn icon(call: &Call, package: &str) -> Outcome {
        entry(package)?;
        let (tx, rx) = mpsc::channel();
        let id = format!("{package}.desktop");
        call.ui.on_main(Box::new(move || {
            // Everything GTK-side happens here, on the main thread; only the PNG bytes leave it.
            // Looked up by its desktop id, not by listing every installed app on the main thread.
            let png = desktop_entry::by_id(&id)
                .and_then(|info| info.icon())
                .and_then(|icon| {
                    gtk::IconTheme::default()?.lookup_by_gicon(&icon, ICON, gtk::IconLookupFlags::FORCE_SIZE)
                })
                .and_then(|info| info.load_icon().ok())
                .and_then(|pixbuf| pixbuf.save_to_bufferv("png", &[]).ok());
            let _ = tx.send(png);
        }));
        let png = rx
            .recv_timeout(WAIT)
            .map_err(|_| BridgeError::new("failed", "The icon did not come back in time"))?;
        let png = png.ok_or_else(|| BridgeError::new("unavailable", "The app has no icon this computer can draw"))?;
        Ok(wire(&png))
    }

    pub fn launch(package: &str) -> Outcome {
        let app = entry(package)?;
        match app.launch(&[], None::<&gio::AppLaunchContext>) {
            Ok(()) => Ok(Value::Null),
            Err(_) => Err(BridgeError::new("unavailable", "That app cannot be opened")),
        }
    }

    #[cfg(test)]
    mod tests {
        use super::super::valid;
        use super::{first_with, under_usr};
        use std::fs;

        #[test]
        fn desktop_ids() {
            for good in ["firefox", "org.gnome.Calculator", "a", "my_app-2.beta"] {
                assert!(valid(good), "{good}");
            }
            let long = "a".repeat(256);
            for bad in ["", "-x", ".x", "a/b", "a b", "a;b", "../x", "a$(id)", long.as_str()] {
                assert!(!valid(bad), "{bad}");
            }
        }

        #[test]
        fn the_first_folder_with_the_file_decides_under_usr() {
            let user = tempfile::tempdir().unwrap();
            let system = tempfile::tempdir().unwrap();
            fs::create_dir_all(user.path().join("applications")).unwrap();
            fs::create_dir_all(system.path().join("applications")).unwrap();
            fs::write(system.path().join("applications/tool.desktop"), "").unwrap();
            let dirs = [user.path().to_path_buf(), system.path().to_path_buf()];
            assert_eq!(first_with("tool.desktop", &dirs), Some(&dirs[1]));
            assert!(!under_usr("tool.desktop", &dirs), "a folder outside /usr is not a system app");
            assert!(!under_usr("missing.desktop", &dirs));
        }
    }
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

    #[cfg(target_os = "macos")]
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
