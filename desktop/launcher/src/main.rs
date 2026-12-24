//! The program inside each web app's Mac app. macOS ties the permissions a user gave an app to this program's exact
//! bytes, so it has to stay the same across updates: it only checks that Barebone's library is signed with our key,
//! loads it and calls `barebone_main`. Everything that changes belongs in the library.
//!
//! After a change here, raise `LAUNCHER` in ../../src/launchers/mac.rs: every web app then gets the new launcher, and macOS
//! asks for each permission again.
use ed25519_dalek::{Signature, VerifyingKey};
use std::{
    env,
    ffi::{c_char, c_void, CStr, CString},
    fs,
    os::unix::ffi::OsStrExt,
    path::{Path, PathBuf},
    process::ExitCode,
};

fn main() -> ExitCode {
    let error = match start() {
        Ok(code) => return ExitCode::from(code as u8),
        Err(e) => e,
    };
    eprintln!("barebone launcher: {error}");
    notice("This app could not start", "Open Barebone, then try again. If that does not help, install Barebone again.");
    ExitCode::FAILURE
}

fn start() -> Result<i32, String> {
    let key = public_key(env!("PUBLIC_KEY")).ok_or("built without a public key")?;
    let current = data_dir().ok_or("HOME is not set")?.join("lib/current");
    // An update can remove the version `current` pointed to a moment ago; then it points to the new one.
    let library = checked(&current, &key).or_else(|_| checked(&current, &key))?;
    load(&library)
}

/// Same rule as `data_dir` in ../../src/cli.rs.
fn data_dir() -> Option<PathBuf> {
    match env::var_os("BAREBONE_DATA_DIR") {
        Some(dir) => Some(dir.into()),
        None => Some(PathBuf::from(env::var_os("HOME")?).join("Library/Application Support/Barebone")),
    }
}

/// The library in the folder `current` links to, if our key signed it.
///
/// The file is loaded by path after this check, so a program that swaps it in between still wins. macOS offers no way
/// to load the checked bytes themselves; only a folder that needs an administrator to write would close this.
fn checked(current: &Path, key: &VerifyingKey) -> Result<PathBuf, String> {
    let folder = fs::canonicalize(current).map_err(|e| format!("{}: {e}", current.display()))?;
    let library = folder.join("libbarebone.dylib");
    let read = |path: &Path| fs::read(path).map_err(|e| format!("{}: {e}", path.display()));
    let signature = Signature::from_slice(&read(&folder.join("libbarebone.dylib.sig"))?).map_err(|e| e.to_string())?;
    key.verify_strict(&read(&library)?, &signature).map_err(|_| format!("{} is not signed by Barebone", library.display()))?;
    Ok(library)
}

fn load(library: &Path) -> Result<i32, String> {
    let path = CString::new(library.as_os_str().as_bytes()).map_err(|e| e.to_string())?;
    // SAFETY: both strings end in NUL, and `barebone_main` has this type in every library we sign.
    unsafe {
        let handle = libc::dlopen(path.as_ptr(), libc::RTLD_NOW | libc::RTLD_LOCAL);
        let main = if handle.is_null() { handle } else { libc::dlsym(handle, c"barebone_main".as_ptr()) };
        if main.is_null() {
            return Err(CStr::from_ptr(libc::dlerror()).to_string_lossy().into_owned());
        }
        Ok(std::mem::transmute::<*mut c_void, extern "C" fn() -> i32>(main)())
    }
}

fn public_key(text: &str) -> Option<VerifyingKey> {
    VerifyingKey::from_bytes(&base64(text)?.try_into().ok()?).ok()
}

fn base64(text: &str) -> Option<Vec<u8>> {
    const ALPHABET: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let (mut out, mut bits, mut count) = (Vec::new(), 0u32, 0);
    for c in text.trim_end_matches('=').bytes() {
        bits = bits << 6 | ALPHABET.iter().position(|a| *a == c)? as u32;
        count += 6;
        if count >= 8 {
            count -= 8;
            out.push((bits >> count) as u8);
        }
    }
    Some(out)
}

/// A system notice that stays after this process ends.
fn notice(title: &str, text: &str) {
    type Ref = *const c_void;
    #[link(name = "CoreFoundation", kind = "framework")]
    extern "C" {
        fn CFStringCreateWithCString(allocator: Ref, text: *const c_char, encoding: u32) -> Ref;
        fn CFUserNotificationDisplayNotice(
            timeout: f64, flags: usize, icon: Ref, sound: Ref, localization: Ref, title: Ref, text: Ref, button: Ref,
        ) -> i32;
    }
    const UTF8: u32 = 0x0800_0100;
    let none = std::ptr::null();
    let string = |s: &str| CString::new(s).map(|s| unsafe { CFStringCreateWithCString(none, s.as_ptr(), UTF8) });
    if let (Ok(title), Ok(text)) = (string(title), string(text)) {
        // SAFETY: valid strings; every other reference may be null.
        unsafe { CFUserNotificationDisplayNotice(0.0, 0, none, none, none, title, text, none) };
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ed25519_dalek::{Signer, SigningKey};

    #[test]
    fn only_a_library_signed_with_our_key_passes() {
        let dir = tempfile::tempdir().unwrap();
        let (ours, other) = (SigningKey::from_bytes(&[1; 32]), SigningKey::from_bytes(&[2; 32]));
        let write = |name: &str, bytes: &[u8]| fs::write(dir.path().join(name), bytes).unwrap();
        let check = || checked(dir.path(), &ours.verifying_key());
        write("libbarebone.dylib", b"code");
        assert!(check().is_err(), "no signature");
        write("libbarebone.dylib.sig", &other.sign(b"code").to_bytes());
        assert!(check().is_err(), "another key");
        write("libbarebone.dylib.sig", &ours.sign(b"code").to_bytes());
        assert!(check().is_ok());
        write("libbarebone.dylib", b"c0de");
        assert!(check().is_err(), "changed after signing");
    }

    #[test]
    fn reads_the_public_key() {
        // base64 of the public key of the secret [1; 32], as `mac-signing.ts public` prints it.
        let key = SigningKey::from_bytes(&[1; 32]).verifying_key();
        assert_eq!(public_key("iojj3XQJ8ZX9UtstPLpdcspnCb8dlBIb83SIAbQPb1w="), Some(key));
        assert_eq!(public_key(""), None);
        assert_eq!(public_key("not base64!"), None);
    }
}
