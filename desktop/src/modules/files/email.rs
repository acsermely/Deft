//! files.share on Linux. The desktop portals have no share sheet. The stand-in is the e-mail portal: after the user
//! confirms, it opens the e-mail program's composer with the file attached, and the user sends it there. Barebone
//! cannot see whether the mail was sent, so the call says only that the composer opened.
use crate::{
    modules::{confirm_change, notifications::session_bus, Call},
    types::{BridgeError, Outcome},
};
use serde_json::Value;
use std::{collections::HashMap, fs::File, path::PathBuf};
use zbus::{
    blocking::Proxy,
    zvariant::{Fd, OwnedObjectPath, OwnedValue, Value as Variant},
};

const PORTAL: &str = "org.freedesktop.portal.Desktop";
const PORTAL_PATH: &str = "/org/freedesktop/portal/desktop";
const EMAIL: &str = "org.freedesktop.portal.Email";

pub fn share(call: &Call, path: PathBuf) -> Outcome {
    let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
    confirm_change(call, &format!("Send “{name}” by e-mail?"), "Compose")?;
    let bus = session_bus()?;
    // The portal must offer the e-mail interface: its version is read first, so a portal without it says so.
    let properties = Proxy::new(&bus, PORTAL, PORTAL_PATH, "org.freedesktop.DBus.Properties")
        .map_err(|_| unsupported())?;
    let _: OwnedValue = properties
        .call("Get", &(EMAIL, "version"))
        .map_err(|_| unsupported())?;
    let file = File::open(&path).map_err(|_| BridgeError::new("failed", "Could not open the file"))?;
    let attachments: Vec<Fd<'static>> = vec![Fd::from(std::os::fd::OwnedFd::from(file))];
    let mut options: HashMap<&str, Variant> = HashMap::new();
    options.insert("subject", Variant::from(name.as_str()));
    options.insert("attachment_fds", Variant::from(attachments));
    let email = Proxy::new(&bus, PORTAL, PORTAL_PATH, EMAIL).map_err(|_| unsupported())?;
    // The answer is a request object; the composer's own result is not waited for.
    let _: OwnedObjectPath = email
        .call("ComposeEmail", &("", options))
        .map_err(|_| BridgeError::new("unavailable", "The e-mail portal could not open a message"))?;
    Ok(Value::Null)
}

fn unsupported() -> BridgeError {
    BridgeError::new(
        "unsupported",
        "Sharing needs the desktop's e-mail portal: install xdg-desktop-portal and an e-mail program",
    )
}
