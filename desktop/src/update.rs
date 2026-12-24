//! Updates Barebone.app on macOS (Linux has its package manager). barebone.dev has a small file that names the newest
//! version, with a signature by the key that signs the web apps' library. It covers the version and the checksum of the
//! download, so neither the site nor the network can send another program, or an old version as a new one.
use crate::launchers;
use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::{ffi::CString, fs, os::unix::ffi::OsStrExt, path::Path, process::Command, time::Duration};

/// scripts/publish-desktop.sh uploads both files.
const SITE: &str = "https://barebone.dev/download";
const INFO: &str = "Barebone-mac.json";
const ZIP: &str = "Barebone-mac.zip";
const MAX_ZIP: u64 = 200 * 1024 * 1024;
/// How often to look, in time the Mac is awake.
pub const EVERY: Duration = Duration::from_secs(4 * 60 * 60);

#[derive(Clone, Debug, PartialEq, Deserialize)]
pub struct Update {
    pub version: String,
    /// Of the zip, in hex.
    sha256: String,
    /// Base64, of [`signed_text`].
    signature: String,
}

/// What the menu shows.
#[derive(Default)]
pub enum Status {
    /// This copy cannot update itself (`cargo run`, or a `--dev-key` build).
    #[default]
    Off,
    Idle,
    Found(Update),
    Installing,
}

impl Status {
    pub fn new() -> Self {
        if site().is_some() && launchers::own_bundle().is_some() { Self::Idle } else { Self::Off }
    }

    /// The menu item's text, and whether it can be chosen.
    pub fn label(&self) -> Option<(String, bool)> {
        match self {
            Self::Off => None,
            Self::Idle => Some(("Check for Updates…".into(), true)),
            Self::Found(update) => Some((format!("Update to {} and Restart", update.version), true)),
            Self::Installing => Some(("Updating…".into(), false)),
        }
    }
}

/// Where the updates are. A release never takes another address, and a throwaway key has no updates of its own.
fn site() -> Option<String> {
    if barebone_launcher::DEV { std::env::var("BAREBONE_UPDATE_SITE").ok() } else { Some(SITE.into()) }
}

/// The published version, if it is newer than this one. Not on the main thread.
pub fn check() -> Result<Option<Update>, String> {
    let site = site().ok_or("This build has no updates")?;
    let info = get(&format!("{site}/{INFO}"), 64 * 1024)?;
    newer(&info, env!("CARGO_PKG_VERSION"), barebone_launcher::PUBLIC_KEY)
}

fn newer(info: &[u8], current: &str, public_key: &str) -> Result<Option<Update>, String> {
    let update: Update = serde_json::from_slice(info).map_err(|_| "The update information is not readable")?;
    if !barebone_launcher::is_signed_text(&signed_text(&update), &update.signature, public_key) {
        return Err("The update is not signed by Barebone".into());
    }
    let (new, old) = (numbers(&update.version), numbers(current));
    if new.is_none() || old.is_none() {
        return Err("The update has no usable version".into());
    }
    Ok((new > old).then_some(update))
}

/// scripts/mac-signing.ts signs the same text.
fn signed_text(update: &Update) -> String {
    format!("barebone-mac-update {} {}", update.version, update.sha256)
}

fn numbers(version: &str) -> Option<Vec<u64>> {
    version.split('.').map(|part| part.parse().ok()).collect()
}

/// Downloads `update` and puts it in the place of the running Barebone.app. Not on the main thread. [`restart`] then
/// starts it, and its first start gives the web apps the new library.
pub fn install(update: &Update) -> Result<(), String> {
    let site = site().ok_or("This build has no updates")?;
    let bundle = launchers::own_bundle().ok_or("Barebone.app was not found")?;
    // macOS runs a freshly downloaded app from a read-only copy until someone moves it.
    if bundle.starts_with("/private/var/folders") || !bundle.exists() {
        return Err("Move Barebone to the Applications folder, open it there and try again.".into());
    }
    // Cloudflare keeps a copy of each address; the version makes a new release a new address.
    let zip = get(&format!("{site}/{ZIP}?v={}", update.version), MAX_ZIP)?;
    let digest: String = Sha256::digest(&zip).iter().map(|b| format!("{b:02x}")).collect();
    if digest != update.sha256 {
        return Err("The download is damaged or was just replaced. Try again in a few minutes.".into());
    }
    // Next to the app, because the exchange works only within one disk.
    let work = bundle.with_file_name(".Barebone-update");
    let _ = fs::remove_dir_all(&work);
    let folder = bundle.parent().unwrap_or(&bundle).display();
    fs::create_dir(&work).map_err(|e| format!("Barebone cannot change the folder {folder}: {e}"))?;
    let result = unpack(&zip, &work, &update.version).and_then(|new| exchange(&new, &bundle));
    // Holds the old version now, or what is left of a failed try.
    let _ = fs::remove_dir_all(&work);
    result
}

fn unpack(zip: &[u8], work: &Path, version: &str) -> Result<std::path::PathBuf, String> {
    let (file, app) = (work.join(ZIP), work.join("Barebone.app"));
    fs::write(&file, zip).map_err(|e| e.to_string())?;
    launchers::run(Command::new("/usr/bin/ditto").args(["-x", "-k"]).arg(&file).arg(work))?;
    if launchers::version(&app).as_deref() != Some(version) {
        return Err("The download holds another version".into());
    }
    Ok(app)
}

/// Swaps the two in one step, so there is a whole Barebone.app at every moment.
fn exchange(new: &Path, old: &Path) -> Result<(), String> {
    let path = |p: &Path| CString::new(p.as_os_str().as_bytes()).map_err(|e| e.to_string());
    let (from, to) = (path(new)?, path(old)?);
    // SAFETY: both strings end in NUL.
    if unsafe { libc::renamex_np(from.as_ptr(), to.as_ptr(), libc::RENAME_SWAP) } == 0 {
        return Ok(());
    }
    Err(format!("Barebone could not be replaced: {}", std::io::Error::last_os_error()))
}

/// Opens Barebone.app again once this process has ended. The caller quits.
pub fn restart() -> Result<(), String> {
    let bundle = launchers::own_bundle().ok_or("Barebone.app was not found")?;
    let open = launchers::open_command(&bundle, None);
    Command::new("/bin/sh")
        .args(["-c", r#"while kill -0 "$0" 2>/dev/null; do sleep 0.1; done; exec "$@""#])
        .arg(std::process::id().to_string())
        .arg(open.get_program())
        .args(open.get_args())
        .spawn()
        .map(|_| ())
        .map_err(|e| e.to_string())
}

fn get(address: &str, limit: u64) -> Result<Vec<u8>, String> {
    let agent: ureq::Agent = ureq::Agent::config_builder()
        .timeout_connect(Some(Duration::from_secs(20)))
        .timeout_global(Some(Duration::from_secs(15 * 60)))
        .https_only(!barebone_launcher::DEV)
        .build()
        .into();
    let failed = |e: ureq::Error| format!("Could not load the update: {e}");
    agent.get(address).call().map_err(failed)?.body_mut().with_config().limit(limit).read_to_vec().map_err(failed)
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::{prelude::BASE64_STANDARD, Engine};
    use ed25519_dalek::{Signer, SigningKey};

    /// The public key of the secret [1; 32].
    const KEY: &str = "iojj3XQJ8ZX9UtstPLpdcspnCb8dlBIb83SIAbQPb1w=";

    fn info(version: &str, signed_version: &str) -> Vec<u8> {
        let text = format!("barebone-mac-update {signed_version} abc");
        let signature = BASE64_STANDARD.encode(SigningKey::from_bytes(&[1; 32]).sign(text.as_bytes()).to_bytes());
        serde_json::json!({ "version": version, "sha256": "abc", "signature": signature }).to_string().into_bytes()
    }

    #[test]
    fn only_a_newer_version_is_an_update() {
        let found = |version: &str| newer(&info(version, version), "0.9.1", KEY).unwrap().is_some();
        assert!(found("0.10.0") && found("1.0.0") && found("0.9.2"));
        assert!(!found("0.9.1") && !found("0.9.0") && !found("0.8.12"));
        assert!(newer(&info("new", "new"), "0.9.1", KEY).is_err());
    }

    #[test]
    fn an_old_version_cannot_pass_as_a_new_one() {
        assert!(newer(&info("2.0.0", "0.1.0"), "0.9.1", KEY).unwrap_err().contains("not signed"));
        assert!(newer(&info("2.0.0", "2.0.0"), "0.9.1", "").is_err());
        assert!(newer(b"<html>", "0.9.1", KEY).is_err());
    }

    #[test]
    fn exchange_swaps_two_folders() {
        let dir = tempfile::tempdir().unwrap();
        let (a, b) = (dir.path().join("a"), dir.path().join("b"));
        for path in [&a, &b] {
            fs::create_dir(path).unwrap();
            fs::write(path.join("name"), path.to_str().unwrap()).unwrap();
        }
        exchange(&a, &b).unwrap();
        assert_eq!(fs::read_to_string(b.join("name")).unwrap(), a.to_str().unwrap());
        assert_eq!(fs::read_to_string(a.join("name")).unwrap(), b.to_str().unwrap());
        assert!(exchange(&dir.path().join("missing"), &b).is_err());
    }
}
