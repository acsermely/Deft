//! The program inside each web app's Mac app. macOS ties the permissions a user gave an app to this program's exact
//! bytes, so it has to stay the same across updates: it only checks that Barebone's library is signed with our key,
//! loads it and calls `barebone_main`. Everything that changes belongs in the library.
//!
//! After a change here, raise `LAUNCHER` in ../../src/launchers/mac.rs: every web app then gets the new launcher, and
//! macOS asks for each permission again.
//!
//! It links no framework. CoreFoundation reads the environment when it is loaded, which has to be after [`clean`].
use barebone_launcher::{is_signed, DEV, PUBLIC_KEY};
use std::{
    env,
    ffi::{c_char, c_void, CStr, CString, OsStr, OsString},
    fs,
    os::unix::ffi::{OsStrExt, OsStringExt},
    path::{Path, PathBuf},
    process::ExitCode,
    thread,
    time::Duration,
};

/// `barebone_main` in the library (../../src/lib.rs).
type Main = extern "C" fn() -> i32;

fn main() -> ExitCode {
    let error = match start() {
        Ok(main) => return ExitCode::from(main() as u8),
        Err(e) => e,
    };
    eprintln!("barebone launcher: {error}");
    notice("This app could not start", "Open Barebone, then try again. If that does not help, install Barebone again.");
    ExitCode::FAILURE
}

fn start() -> Result<Main, String> {
    let home = home().ok_or("no home folder")?;
    clean(&home);
    let data = match env::var_os("BAREBONE_DATA_DIR") {
        Some(dir) => PathBuf::from(dir),
        None => home.join("Library/Application Support/Barebone"),
    };
    let current = data.join("lib/current");
    let attempt = || checked(&current, PUBLIC_KEY).and_then(|library| load(&library));
    // An update can remove the version `current` pointed to a moment ago, before or after the check.
    attempt().or_else(|_| {
        thread::sleep(Duration::from_millis(200));
        attempt()
    })
}

/// The user's home folder as the system knows it, not as `$HOME` says.
fn home() -> Option<PathBuf> {
    // SAFETY: no other thread runs yet, and the text is copied before anything else can change it.
    let dir = unsafe {
        let user = libc::getpwuid(libc::getuid());
        if user.is_null() || (*user).pw_dir.is_null() {
            return None;
        }
        CStr::from_ptr((*user).pw_dir).to_bytes().to_vec()
    };
    (!dir.is_empty()).then(|| OsString::from_vec(dir).into())
}

/// Drops what whoever started this app put into its environment. Any program can start it with one of its own
/// (`open --env`), and another data folder, home folder or `PATH` would run that program's page or tools with the
/// permissions the user gave this app.
fn clean(home: &Path) {
    for (name, _) in env::vars_os() {
        if !keeps(&name, DEV) {
            env::remove_var(name);
        }
    }
    env::set_var("HOME", home);
    env::set_var("PATH", "/usr/bin:/bin:/usr/sbin:/sbin");
}

fn keeps(name: &OsStr, dev: bool) -> bool {
    let name = name.to_string_lossy();
    matches!(&*name, "USER" | "LOGNAME" | "LANG" | "__CF_USER_TEXT_ENCODING")
        || name.starts_with("LC_")
        // Tests with a data folder of their own.
        || dev && name.starts_with("BAREBONE_")
}

/// The library in the folder `current` links to, if `key` signed it.
///
/// The file is loaded by path after this check, so a program that swaps it in between still wins. macOS offers no way
/// to load the checked bytes themselves; only a folder that needs an administrator to write would close this.
fn checked(current: &Path, key: &str) -> Result<PathBuf, String> {
    let folder = fs::canonicalize(current).map_err(|e| format!("{}: {e}", current.display()))?;
    let library = folder.join("libbarebone.dylib");
    let read = |path: &Path| fs::read(path).map_err(|e| format!("{}: {e}", path.display()));
    if !is_signed(&read(&library)?, &read(&folder.join("libbarebone.dylib.sig"))?, key) {
        return Err(format!("{} is not signed by Barebone", library.display()));
    }
    Ok(library)
}

fn load(library: &Path) -> Result<Main, String> {
    let path = CString::new(library.as_os_str().as_bytes()).map_err(|e| e.to_string())?;
    // SAFETY: both strings end in NUL, and `barebone_main` has this type in every library we sign.
    unsafe {
        let handle = libc::dlopen(path.as_ptr(), libc::RTLD_NOW | libc::RTLD_LOCAL);
        let main = if handle.is_null() { handle } else { libc::dlsym(handle, c"barebone_main".as_ptr()) };
        if main.is_null() {
            return Err(CStr::from_ptr(libc::dlerror()).to_string_lossy().into_owned());
        }
        Ok(std::mem::transmute::<*mut c_void, Main>(main))
    }
}

/// A system notice that stays after this process ends.
fn notice(title: &str, text: &str) {
    type Ref = *const c_void;
    type MakeString = extern "C" fn(Ref, *const c_char, u32) -> Ref;
    type Display = extern "C" fn(f64, usize, Ref, Ref, Ref, Ref, Ref, Ref) -> i32;
    const UTF8: u32 = 0x0800_0100;
    let none = std::ptr::null();
    let (Ok(title), Ok(text)) = (CString::new(title), CString::new(text)) else { return };
    // SAFETY: the two functions have these types; every reference but the title may be null.
    unsafe {
        let framework = c"/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation";
        let handle = libc::dlopen(framework.as_ptr(), libc::RTLD_NOW);
        if handle.is_null() {
            return;
        }
        let string = libc::dlsym(handle, c"CFStringCreateWithCString".as_ptr());
        let display = libc::dlsym(handle, c"CFUserNotificationDisplayNotice".as_ptr());
        if string.is_null() || display.is_null() {
            return;
        }
        let string = std::mem::transmute::<*mut c_void, MakeString>(string);
        let display = std::mem::transmute::<*mut c_void, Display>(display);
        display(0.0, 0, none, none, none, string(none, title.as_ptr(), UTF8), string(none, text.as_ptr(), UTF8), none);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_starter_cannot_choose_folders_or_tools() {
        for name in ["BAREBONE_DATA_DIR", "BAREBONE_APPS_DIR", "HOME", "CFFIXED_USER_HOME", "PATH", "TMPDIR", "DYLD_INSERT_LIBRARIES"] {
            assert!(!keeps(OsStr::new(name), false), "{name}");
        }
        assert!(keeps(OsStr::new("BAREBONE_DATA_DIR"), true));
        assert!(!keeps(OsStr::new("HOME"), true));
        assert!(keeps(OsStr::new("LANG"), false) && keeps(OsStr::new("LC_ALL"), false));
        assert!(home().is_some_and(|home| home.is_dir()));
    }

    #[test]
    fn an_unsigned_or_missing_library_is_refused() {
        let dir = tempfile::tempdir().unwrap();
        assert!(checked(&dir.path().join("current"), PUBLIC_KEY).is_err());
        fs::write(dir.path().join("libbarebone.dylib"), "code").unwrap();
        fs::write(dir.path().join("libbarebone.dylib.sig"), [0; 64]).unwrap();
        assert!(checked(dir.path(), PUBLIC_KEY).unwrap_err().contains("not signed"));
    }
}
