//! Evolution Data Server (EDS) over the session bus: the calendars and address books it holds, and the services that
//! open them. GNOME Calendar and GNOME Contacts use it too, and it holds the accounts from GNOME Settings, so any
//! desktop can use the same data by installing it.
//!
//! Every assumption about EDS 3.x is in this comment, because none of it can be checked without EDS installed:
//! - Sources: a service `org.gnome.evolution.dataserver.Sources<N>` serves an ObjectManager at
//!   `/org/gnome/evolution/dataserver/SourceManager`. Each source object has `org.gnome.evolution.dataserver.Source`
//!   with the strings `UID` and `Data`. `Data` is a key file: a `[Data Source]` group (`DisplayName`, `Enabled`) and a
//!   `[Calendar]` or `[Address Book]` group for the kind of source.
//! - Factories: `OpenCalendar(s uid)` on `/org/gnome/evolution/dataserver/CalendarFactory` and `OpenAddressBook(s uid)`
//!   on `.../AddressBookFactory` return an object path and the bus name of the service holding it. The order of the
//!   two strings is read from their contents: the path is the one that starts with '/'.
//! - Objects: `org.gnome.evolution.dataserver.Calendar` and `...AddressBook` have `Open()` (replies with an `as`), and the
//!   methods the callers use. The `Writable` property says whether changes are accepted.
//! - Service names carry the version as a suffix (`Calendar8`, `AddressBook10`), so the highest one that is installed
//!   or running is used.
pub mod ical;

use crate::types::BridgeError;
use serde::Serialize;
use std::collections::HashMap;
use zbus::{
    blocking::{fdo::DBusProxy, Connection, Proxy},
    zvariant::{DynamicDeserialize, DynamicType, OwnedObjectPath, OwnedValue},
};

const SOURCES: &str = "org.gnome.evolution.dataserver.Sources";
const SOURCE_MANAGER: &str = "/org/gnome/evolution/dataserver/SourceManager";
const SOURCE_IFACE: &str = "org.gnome.evolution.dataserver.Source";

/// A key file, as `section -> key -> value`.
pub type Ini = HashMap<String, HashMap<String, String>>;

/// The kinds of source this module opens.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Kind {
    Calendar,
    AddressBook,
}

impl Kind {
    /// The key-file group that marks a source of this kind.
    pub fn group(self) -> &'static str {
        match self {
            Kind::Calendar => "Calendar",
            Kind::AddressBook => "Address Book",
        }
    }

    fn service_prefix(self) -> &'static str {
        match self {
            Kind::Calendar => "org.gnome.evolution.dataserver.Calendar",
            Kind::AddressBook => "org.gnome.evolution.dataserver.AddressBook",
        }
    }

    fn factory_path(self) -> &'static str {
        match self {
            Kind::Calendar => "/org/gnome/evolution/dataserver/CalendarFactory",
            Kind::AddressBook => "/org/gnome/evolution/dataserver/AddressBookFactory",
        }
    }

    fn factory_iface(self) -> &'static str {
        match self {
            Kind::Calendar => "org.gnome.evolution.dataserver.CalendarFactory",
            Kind::AddressBook => "org.gnome.evolution.dataserver.AddressBookFactory",
        }
    }

    fn open_method(self) -> &'static str {
        match self {
            Kind::Calendar => "OpenCalendar",
            Kind::AddressBook => "OpenAddressBook",
        }
    }

    /// The interface of the opened source (`Open`, `GetObjectList`, ... or `GetContactList`, ...).
    pub fn object_iface(self) -> &'static str {
        match self {
            Kind::Calendar => "org.gnome.evolution.dataserver.Calendar",
            Kind::AddressBook => "org.gnome.evolution.dataserver.AddressBook",
        }
    }
}

/// A source as EDS lists it.
#[derive(Clone, Debug)]
pub struct Source {
    pub uid: String,
    pub name: String,
    pub ini: Ini,
}

/// Where an opened source lives on the bus.
#[derive(Clone, Debug)]
pub struct Remote {
    pub bus: String,
    pub path: String,
}

/// EDS is missing or not answering. The message names the package.
pub fn unavailable() -> BridgeError {
    BridgeError::new(
        "unavailable",
        "Evolution Data Server is not running. Install evolution-data-server and start it (it runs with your desktop's accounts)",
    )
}

/// A failed call. A service that is gone or not answering counts as unavailable.
pub fn failed(error: zbus::Error) -> BridgeError {
    if let zbus::Error::MethodError(name, _, _) = &error {
        let gone = [
            "org.freedesktop.DBus.Error.ServiceUnknown",
            "org.freedesktop.DBus.Error.NameHasNoOwner",
            "org.freedesktop.DBus.Error.NoReply",
            "org.freedesktop.DBus.Error.Timeout",
        ];
        if gone.contains(&name.to_string().as_str()) {
            return unavailable();
        }
    }
    BridgeError::new("failed", format!("Evolution Data Server: {error}"))
}

/// The newest installed or running service name with this prefix (`...Sources5` for `...Sources`).
pub fn service_name(bus: &Connection, prefix: &str) -> Result<String, BridgeError> {
    let dbus = DBusProxy::new(bus).map_err(|_| unavailable())?;
    let activatable = dbus.list_activatable_names().map_err(|_| unavailable())?;
    let running = dbus.list_names().unwrap_or_default();
    activatable
        .into_iter()
        .chain(running)
        .map(|name| name.to_string())
        .filter_map(|name| {
            let version = name.strip_prefix(prefix)?;
            let number = version.parse::<u32>().ok().filter(|_| version.bytes().all(|b| b.is_ascii_digit()))?;
            Some((number, name))
        })
        .max_by_key(|(number, _)| *number)
        .map(|(_, name)| name)
        .ok_or_else(unavailable)
}

/// A proxy for an object on the bus. The arguments are owned, so the proxy does not borrow them.
pub fn proxy(bus: &Connection, dest: &str, path: &str, iface: &'static str) -> Result<Proxy<'static>, BridgeError> {
    Proxy::new(bus, dest.to_string(), path.to_string(), iface).map_err(|_| unavailable())
}

/// A method call through a proxy, with EDS errors mapped to bridge errors.
pub fn call<B, R>(proxy: &Proxy<'_>, method: &'static str, body: &B) -> Result<R, BridgeError>
where
    B: Serialize + DynamicType,
    R: for<'d> DynamicDeserialize<'d>,
{
    proxy.call(method, body).map_err(failed)
}

pub fn writable(proxy: &Proxy<'_>) -> bool {
    proxy.get_property::<bool>("Writable").unwrap_or(false)
}

/// The bus names of the services one call uses, looked up once for the whole call: each lookup is a round trip to the
/// bus, and a call that opens several calendars would otherwise repeat it for each.
pub struct Services {
    kind: Kind,
    sources: String,
    factory: String,
}

impl Services {
    pub fn new(bus: &Connection, kind: Kind) -> Result<Self, BridgeError> {
        Ok(Self {
            kind,
            sources: service_name(bus, SOURCES)?,
            factory: service_name(bus, kind.service_prefix())?,
        })
    }

    /// As `sources`, using the names already looked up.
    pub fn sources(&self, bus: &Connection) -> Result<Vec<Source>, BridgeError> {
        list_sources(bus, &self.sources, self.kind)
    }

    /// As `open_source`, using the names already looked up.
    pub fn open_source(&self, bus: &Connection, uid: &str) -> Result<Proxy<'static>, BridgeError> {
        let remote = open_at(bus, &self.factory, self.kind, uid)?;
        opened(bus, &remote, self.kind)
    }
}

/// The enabled sources of `kind`, sorted by name. A source whose UID could not be used in an id is left out.
pub fn sources(bus: &Connection, kind: Kind) -> Result<Vec<Source>, BridgeError> {
    let dest = service_name(bus, SOURCES)?;
    list_sources(bus, &dest, kind)
}

fn list_sources(bus: &Connection, dest: &str, kind: Kind) -> Result<Vec<Source>, BridgeError> {
    let manager = proxy(bus, dest, SOURCE_MANAGER, "org.freedesktop.DBus.ObjectManager")?;
    let objects: HashMap<OwnedObjectPath, HashMap<String, HashMap<String, OwnedValue>>> =
        call(&manager, "GetManagedObjects", &())?;
    let mut out = Vec::new();
    for (path, interfaces) in objects {
        let Some(props) = interfaces.get(SOURCE_IFACE) else { continue };
        let Some(data) = text_prop(props, "Data") else { continue };
        let ini = parse_ini(&data);
        let enabled = ini.get("Data Source").and_then(|g| g.get("Enabled")).map(String::as_str) == Some("true");
        if !enabled || !ini.contains_key(kind.group()) {
            continue;
        }
        let uid = text_prop(props, "UID").unwrap_or_else(|| path.as_str().rsplit('/').next().unwrap_or("").to_string());
        // The source UID is the part of an id before the first colon, so it cannot hold one.
        if uid.is_empty() || uid.len() > 256 || uid.contains(':') {
            continue;
        }
        let name = ini
            .get("Data Source")
            .and_then(|g| g.get("DisplayName"))
            .filter(|n| !n.is_empty())
            .cloned()
            .unwrap_or_else(|| uid.clone());
        out.push(Source { uid, name, ini });
    }
    out.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()).then_with(|| a.uid.cmp(&b.uid)));
    Ok(out)
}

fn text_prop(props: &HashMap<String, OwnedValue>, key: &str) -> Option<String> {
    props.get(key).and_then(|v| String::try_from(v.clone()).ok())
}

/// Asks the factory for the source `uid` and returns where its service keeps it.
pub fn open(bus: &Connection, kind: Kind, uid: &str) -> Result<Remote, BridgeError> {
    let dest = service_name(bus, kind.service_prefix())?;
    open_at(bus, &dest, kind, uid)
}

fn open_at(bus: &Connection, dest: &str, kind: Kind, uid: &str) -> Result<Remote, BridgeError> {
    let factory = proxy(bus, dest, kind.factory_path(), kind.factory_iface())?;
    let (first, second): (String, String) = call(&factory, kind.open_method(), &(uid,))?;
    let (path, bus_name) = if first.starts_with('/') { (first, second) } else { (second, first) };
    if !path.starts_with('/') || bus_name.is_empty() {
        return Err(unavailable());
    }
    Ok(Remote { bus: bus_name, path })
}

/// Opens the source and runs its `Open()`, so it can be read and changed.
pub fn open_source(bus: &Connection, kind: Kind, uid: &str) -> Result<Proxy<'static>, BridgeError> {
    let remote = open(bus, kind, uid)?;
    opened(bus, &remote, kind)
}

fn opened(bus: &Connection, remote: &Remote, kind: Kind) -> Result<Proxy<'static>, BridgeError> {
    let object = proxy(bus, &remote.bus, &remote.path, kind.object_iface())?;
    // Open() replies with the backend's properties (an array of strings), which are not needed here.
    let _: Vec<String> = call(&object, "Open", &())?;
    Ok(object)
}

/// A key file: sections of `key=value` lines. Comments and blank lines are skipped.
pub fn parse_ini(text: &str) -> Ini {
    let mut out: Ini = HashMap::new();
    let mut section = String::new();
    for line in text.lines().map(str::trim) {
        if line.is_empty() || line.starts_with('#') || line.starts_with(';') {
            continue;
        }
        if let Some(name) = line.strip_prefix('[').and_then(|l| l.strip_suffix(']')) {
            section = name.to_string();
            out.entry(section.clone()).or_default();
        } else if let Some((key, value)) = line.split_once('=') {
            out.entry(section.clone()).or_default().insert(key.trim().to_string(), value.trim().to_string());
        }
    }
    out
}

/// An id that names an item of a source: `<source UID>:<item UID>`. The item UID may hold colons.
pub fn join_id(source: &str, item: &str) -> String {
    format!("{source}:{item}")
}

pub fn split_id(id: &str) -> Option<(&str, &str)> {
    let (source, item) = id.split_once(':')?;
    (!source.is_empty() && !item.is_empty()).then_some((source, item))
}

/// A string as an S-expression (EDS query language): quoted, with `"` and `\` escaped and control characters
/// turned into spaces, so the text cannot close the string or add an operator.
pub fn sexp_string(text: &str) -> String {
    let mut out = String::with_capacity(text.len() + 2);
    out.push('"');
    for c in text.chars() {
        match c {
            '"' | '\\' => {
                out.push('\\');
                out.push(c);
            }
            c if c.is_control() => out.push(' '),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn key_files_read_sections_and_keys() {
        let ini = parse_ini("# comment\n[Data Source]\nDisplayName = Work\nEnabled=true\n\n[Calendar]\nColor=#ff0000\n");
        assert_eq!(ini["Data Source"]["DisplayName"], "Work");
        assert_eq!(ini["Data Source"]["Enabled"], "true");
        assert_eq!(ini["Calendar"]["Color"], "#ff0000");
    }

    #[test]
    fn ids_split_at_the_first_colon() {
        assert_eq!(split_id(&join_id("src", "a:b@c")), Some(("src", "a:b@c")));
        assert_eq!(split_id("nocolon"), None);
        assert_eq!(split_id(":x"), None);
        assert_eq!(split_id("x:"), None);
    }

    #[test]
    fn query_strings_cannot_leave_their_quotes() {
        assert_eq!(sexp_string("a\"b\\c"), "\"a\\\"b\\\\c\"");
        assert_eq!(sexp_string("x\") (delete \"y"), "\"x\\\") (delete \\\"y\"");
        assert_eq!(sexp_string("line\nbreak"), "\"line break\"");
    }
}
