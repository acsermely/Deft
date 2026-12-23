//! contacts.* through Evolution Data Server: the address books it holds, read and changed through their AddressBook
//! object. The card text is in vcard.rs; the bus assumptions are in eds.rs.
use super::super::eds::{self, ical, Kind};
use super::super::{int, invalid, notifications, text};
use super::vcard;
use crate::events;
use crate::types::{BridgeError, Outcome};
use serde_json::{json, Value};
use std::{
    collections::{HashMap, HashSet},
    sync::{atomic::{AtomicU64, Ordering}, Mutex},
};
use zbus::blocking::{fdo::DBusProxy, Connection, MessageIterator, Proxy};
use zbus::names::BusName;
use zbus::MatchRule;
use zbus::zvariant::OwnedObjectPath;

const VIEW_IFACE: &str = "org.gnome.evolution.dataserver.AddressBookView";
/// Matches every contact, for listing and for the change view.
const ALL: &str = "(contains \"x-evolution-any-field\" \"\")";
const DEFAULT_LIMIT: i64 = 100;
const MAX_LIMIT: i64 = 1000;

/// The apps that used contacts in this process; a change anywhere is reported to each, as on macOS.
static APPS: Mutex<Option<HashSet<String>>> = Mutex::new(None);
/// The address books that have a change view, by "owner path".
static BOOKS: Mutex<Option<HashSet<String>>> = Mutex::new(None);
/// The change views: (sender unique name, view path) -> whether its first batch is in (`Complete` came).
static VIEWS: Mutex<Option<HashMap<(String, String), bool>>> = Mutex::new(None);
/// Whether the watcher thread runs. It has its own connection, so no call can take its messages.
static WATCHING: Mutex<bool> = Mutex::new(false);
/// Changes reported by the views so far; the live test waits on it.
static CHANGES: AtomicU64 = AtomicU64::new(0);

/// How many contact changes the views have reported in this process.
#[cfg(test)]
pub fn changes_seen() -> u64 {
    CHANGES.load(Ordering::SeqCst)
}

/// Called when the app's page closes or reloads. The app stops getting `contacts.changed`; its next contacts call adds
/// it again. Safe to call twice, and quick: it only takes a set out.
pub fn release(app: &str) {
    if let Some(set) = APPS.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
        set.remove(app);
    }
}

pub fn run(app: &str, method: &str, args: &serde_json::Map<String, Value>) -> Outcome {
    let bus = notifications::session_bus()?;
    APPS.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_default().insert(app.to_string());
    match method {
        "contacts.list" => {
            let query = args.get("query").and_then(Value::as_str).unwrap_or("").trim().to_lowercase();
            let limit = limit(args)?;
            let rows = all_rows(&bus)?
                .into_iter()
                .filter(|row| row["name"].as_str().unwrap_or("").to_lowercase().contains(&query))
                .collect();
            Ok(finish(rows, limit))
        }
        "contacts.search" => {
            let query = text(args, "query")?.trim().to_string();
            if query.is_empty() {
                return Err(invalid("query required"));
            }
            let limit = limit(args)?;
            let needle = format!("(contains \"x-evolution-any-field\" {})", eds::sexp_string(&query));
            let mut rows = Vec::new();
            for (source, book) in books(&bus)? {
                for card in contact_list(&book, &needle)? {
                    rows.push(row(&source.uid, &card));
                }
            }
            Ok(finish(rows, limit))
        }
        "contacts.get" => {
            let (source, item) = contact_ref(args)?;
            let book = open_book(&bus, &source)?;
            let card = contact_text(&book, &item)?;
            let parsed = vcard::parse(&card).ok_or_else(|| invalid("not found"))?;
            Ok(row(&source, &parsed))
        }
        "contacts.create" => {
            let name = text(args, "name")?.trim().to_string();
            if name.is_empty() {
                return Err(invalid("name required"));
            }
            let phone = args.get("phone").and_then(Value::as_str).unwrap_or("").trim().to_string();
            let email = args.get("email").and_then(Value::as_str).unwrap_or("").trim().to_string();
            let org = args.get("org").and_then(Value::as_str).unwrap_or("").trim().to_string();
            let (source, book) = writable_book(&bus)?;
            let uid = new_uid()?;
            let lines = vcard::create(&uid, &name, &phone, &email, &org);
            let _: Vec<String> = eds::call(&book, "CreateContacts", &(vec![ical_text(&lines)], 0u32))?;
            Ok(json!({ "rawContactUri": eds::join_id(&source, &uid) }))
        }
        "contacts.update" => {
            let (source, item) = contact_ref(args)?;
            let book = writable(&bus, &source)?;
            let mut lines = ical::unfold(&contact_text(&book, &item)?);
            let field = |key: &str| args.get(key).and_then(Value::as_str).map(str::trim);
            // A blank name leaves the name as it is; the other fields may be blanked to remove them.
            let name = field("name").filter(|n| !n.is_empty());
            vcard::update(&mut lines, name, field("phone"), field("email"), field("org"));
            let _: () = eds::call(&book, "ModifyContacts", &(vec![ical::write(&lines)], 0u32))?;
            Ok(Value::Null)
        }
        "contacts.delete" => {
            let (source, item) = contact_ref(args)?;
            let book = writable(&bus, &source)?;
            let _: () = eds::call(&book, "RemoveContacts", &(vec![item], 0u32))?;
            Ok(Value::Null)
        }
        _ => Err(BridgeError::new("unsupported", format!("No method {method}"))),
    }
}

/// The lines of a card as the text EDS takes (CRLF folded).
fn ical_text(lines: &[String]) -> String {
    ical::write(lines)
}

/// A new contact UID: 16 random bytes in hex.
fn new_uid() -> Result<String, BridgeError> {
    let mut bytes = [0u8; 16];
    getrandom::fill(&mut bytes).map_err(|_| BridgeError::new("failed", "No random numbers"))?;
    let hex: String = bytes.iter().map(|b| format!("{b:02x}")).collect();
    Ok(format!("{hex}@barebone"))
}

fn limit(args: &serde_json::Map<String, Value>) -> Result<usize, BridgeError> {
    Ok(int(args, "limit")?.unwrap_or(DEFAULT_LIMIT).clamp(1, MAX_LIMIT) as usize)
}

fn finish(mut rows: Vec<Value>, limit: usize) -> Value {
    rows.sort_by_cached_key(|r| r["name"].as_str().unwrap_or("").to_lowercase());
    rows.truncate(limit);
    Value::Array(rows)
}

fn row(source: &str, card: &vcard::Card) -> Value {
    let name = if card.name.is_empty() { card.org.clone() } else { card.name.clone() };
    json!({
        "id": eds::join_id(source, &card.uid),
        "name": name,
        "phones": card.phones,
        "emails": card.emails,
        "org": card.org,
    })
}

/// Every contact of every address book, unfiltered; the callers pick.
fn all_rows(bus: &Connection) -> Result<Vec<Value>, BridgeError> {
    let mut rows = Vec::new();
    for (source, book) in books(bus)? {
        for card in contact_list(&book, ALL)? {
            rows.push(row(&source.uid, &card));
        }
    }
    Ok(rows)
}

/// The contact cards of a book matching an EDS query.
fn contact_list(book: &Proxy<'_>, query: &str) -> Result<Vec<vcard::Card>, BridgeError> {
    let texts: Vec<String> = eds::call(book, "GetContactList", &(query.to_string(),))?;
    Ok(texts.iter().filter_map(|t| vcard::parse(t)).collect())
}

/// The text of one card.
fn contact_text(book: &Proxy<'_>, item: &str) -> Result<String, BridgeError> {
    let text: String = eds::call(book, "GetContact", &(item.to_string(),)).map_err(|_| invalid("not found"))?;
    if text.is_empty() {
        return Err(invalid("not found"));
    }
    Ok(text)
}

/// The source UID and the card UID of a contact id.
fn contact_ref(args: &serde_json::Map<String, Value>) -> Result<(String, String), BridgeError> {
    let id = text(args, "id")?;
    let (source, item) = eds::split_id(id).ok_or_else(|| invalid("not found"))?;
    Ok((source.to_string(), item.to_string()))
}

/// The enabled address books that open, each watched for changes. A book that fails is skipped.
fn books(bus: &Connection) -> Result<Vec<(eds::Source, Proxy<'static>)>, BridgeError> {
    let mut out = Vec::new();
    for source in eds::sources(bus, Kind::AddressBook)? {
        if let Ok(book) = eds::open_source(bus, Kind::AddressBook, &source.uid) {
            watch(bus, &book);
            out.push((source, book));
        }
    }
    Ok(out)
}

fn open_book(bus: &Connection, uid: &str) -> Result<Proxy<'static>, BridgeError> {
    if !eds::sources(bus, Kind::AddressBook)?.iter().any(|s| s.uid == uid) {
        return Err(invalid("not found"));
    }
    eds::open_source(bus, Kind::AddressBook, uid)
}

/// The book with this UID, which must accept changes.
fn writable(bus: &Connection, uid: &str) -> Result<Proxy<'static>, BridgeError> {
    let book = open_book(bus, uid)?;
    if !eds::writable(&book) {
        return Err(invalid("this address book cannot be changed"));
    }
    Ok(book)
}

/// The first address book that accepts changes, for a new contact.
fn writable_book(bus: &Connection) -> Result<(String, Proxy<'static>), BridgeError> {
    for source in eds::sources(bus, Kind::AddressBook)? {
        if let Ok(book) = eds::open_source(bus, Kind::AddressBook, &source.uid) {
            if eds::writable(&book) {
                return Ok((source.uid, book));
            }
        }
    }
    Err(BridgeError::new("unavailable", "No address book accepts new contacts; add an account in your desktop settings"))
}

/// The unique name that owns a bus name now. Signals come from the unique name, so matches use it.
fn owner_of(bus: &Connection, name: &str) -> String {
    DBusProxy::new(bus)
        .ok()
        .and_then(|dbus| dbus.get_name_owner(BusName::try_from(name).ok()?).ok())
        .map_or_else(|| name.to_string(), |owner| owner.to_string())
}

/// Starts a view of every contact in the book, once per book. Its changes reach `watcher`.
fn watch(bus: &Connection, book: &Proxy<'_>) {
    let owner = owner_of(bus, &book.destination().to_string());
    let key = format!("{owner} {}", book.path());
    if !BOOKS.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_default().insert(key.clone()) {
        return;
    }
    // The watcher must be listening before the view starts, or the first batch (and its Complete) is missed.
    if !start_watcher() {
        BOOKS.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_default().remove(&key);
        return;
    }
    let started = (|| -> Result<String, BridgeError> {
        // GetView replies with an object path (`o`, not a string).
        let view_path: OwnedObjectPath = eds::call(book, "GetView", &(ALL.to_string(),))?;
        let view = eds::proxy(bus, &owner, view_path.as_str(), VIEW_IFACE)?;
        let _: () = eds::call(&view, "Start", &())?;
        Ok(view_path.to_string())
    })();
    match started {
        Ok(view_path) => {
            VIEWS.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_default().insert((owner, view_path), false);
        }
        Err(_) => {
            BOOKS.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_default().remove(&key);
        }
    }
}

/// Starts the one thread that reads the change signals. Its match rule is added here, before any view starts.
fn start_watcher() -> bool {
    let mut watching = WATCHING.lock().unwrap_or_else(|e| e.into_inner());
    if *watching {
        return true;
    }
    let Ok(own) = Connection::session() else { return false };
    let rule = "type='signal',interface='org.gnome.evolution.dataserver.AddressBookView'";
    let added = DBusProxy::new(&own).ok().zip(MatchRule::try_from(rule).ok()).is_some_and(|(dbus, rule)| dbus.add_match_rule(rule).is_ok());
    if !added {
        return false;
    }
    let messages = MessageIterator::from(own);
    std::thread::spawn(move || watcher(messages));
    *watching = true;
    true
}

fn watcher(messages: MessageIterator) {
    for message in messages {
        let Ok(message) = message else { continue };
        let header = message.header();
        let (Some(sender), Some(path)) = (header.sender(), header.path()) else { continue };
        let key = (sender.to_string(), path.to_string());
        let member = header.member().map(|m| m.to_string()).unwrap_or_default();
        let mut views = VIEWS.lock().unwrap_or_else(|e| e.into_inner());
        let Some(live) = views.get_or_insert_default().get_mut(&key) else { continue };
        match member.as_str() {
            "Complete" => *live = true,
            "ObjectsAdded" | "ObjectsModified" | "ObjectsRemoved" if *live => {
                drop(views);
                CHANGES.fetch_add(1, Ordering::SeqCst);
                let apps: Vec<String> = APPS
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .as_ref()
                    .map(|set| set.iter().cloned().collect())
                    .unwrap_or_default();
                for app in apps {
                    events::emit(&app, "contacts.changed", json!({}));
                }
            }
            _ => {}
        }
    }
}

/// Live tests against a running Evolution Data Server. They add and remove one test contact in the built-in address
/// book. Run with: `cargo test live_contacts -- --ignored`.
#[cfg(test)]
mod live {
    use super::*;
    use serde_json::json;

    fn args(value: Value) -> serde_json::Map<String, Value> {
        value.as_object().cloned().unwrap_or_default()
    }

    #[test]
    #[ignore]
    fn live_contacts_round_trip() {
        let created = run(
            "test",
            "contacts.create",
            &args(json!({ "name": "Barebone Test Person", "phone": "+36 30 000 0000", "email": "test@example.com", "org": "Barebone" })),
        )
        .expect("create");
        let id = created["rawContactUri"].as_str().unwrap().to_string();

        let found = run("test", "contacts.search", &args(json!({ "query": "Barebone Test" }))).expect("search");
        let mine = found.as_array().unwrap().iter().find(|c| c["id"] == id).expect("found by search");
        assert_eq!(mine["phones"], json!(["+36 30 000 0000"]));
        assert_eq!(mine["emails"], json!(["test@example.com"]));
        assert_eq!(mine["org"], "Barebone");

        let got = run("test", "contacts.get", &args(json!({ "id": id }))).expect("get");
        assert_eq!(got["name"], "Barebone Test Person");

        let listed = run("test", "contacts.list", &args(json!({ "query": "barebone test" }))).expect("list");
        assert!(listed.as_array().unwrap().iter().any(|c| c["id"] == id), "{listed}");

        run("test", "contacts.update", &args(json!({ "id": id, "phone": "+36 31 111 1111", "email": "" }))).expect("update");
        let got = run("test", "contacts.get", &args(json!({ "id": id }))).expect("get after update");
        assert_eq!(got["phones"], json!(["+36 31 111 1111"]));
        assert_eq!(got["emails"], json!([]));

        run("test", "contacts.delete", &args(json!({ "id": id }))).expect("delete");
        let after = run("test", "contacts.search", &args(json!({ "query": "Barebone Test" }))).expect("search after");
        assert!(!after.as_array().unwrap().iter().any(|c| c["id"] == id));
    }

    /// A contact with fields this module does not write (a photo, a typed second e-mail, an X- property, categories),
    /// written straight through EDS: a name-only update must keep every one of them.
    #[test]
    #[ignore]
    fn live_contacts_keep_unknown_fields() {
        let bus = notifications::session_bus().expect("bus");
        let book = eds::open_source(&bus, Kind::AddressBook, "system-address-book").expect("open book");
        let uid = format!("live-keep-{}@barebone", std::process::id());
        let card = format!(
            "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:{uid}\r\nFN:Keep Me\r\nN:Me;Keep;;;\r\nTEL;TYPE=CELL:+36 30 1\r\n\
             EMAIL;TYPE=INTERNET:first@example.com\r\nEMAIL;TYPE=WORK:second@example.com\r\n\
             PHOTO;ENCODING=b;TYPE=JPEG:/9j/4AAQSkZJRg==\r\nX-CUSTOM:keep me\r\nCATEGORIES:Friends,Test\r\nEND:VCARD\r\n"
        );
        let _: Vec<String> = eds::call(&book, "CreateContacts", &(vec![card], 0u32)).expect("create");
        let id = eds::join_id("system-address-book", &uid);
        run("test", "contacts.update", &args(json!({ "id": id, "name": "Renamed Keeper" }))).expect("update name");

        let stored: String = eds::call(&book, "GetContact", &(uid.clone(),)).expect("get raw");
        let lines = ical::unfold(&stored);
        assert!(stored.contains("FN:Renamed Keeper"), "{stored}");
        assert!(ical::find(&lines, "PHOTO").is_some(), "photo lost: {stored}");
        assert!(stored.contains("second@example.com"), "second e-mail lost: {stored}");
        assert!(stored.contains("X-CUSTOM:keep me"), "X- property lost: {stored}");
        assert!(stored.contains("CATEGORIES:Friends,Test"), "categories lost: {stored}");
        let _: () = eds::call(&book, "RemoveContacts", &(vec![uid], 0u32)).expect("remove");
    }

    /// A change made from another D-Bus connection (as GNOME Contacts would) reaches the change view.
    #[test]
    #[ignore]
    fn live_contacts_changed_from_another_connection() {
        // Starting a listing starts the change views of the address books.
        run("test", "contacts.list", &args(json!({}))).expect("list");
        std::thread::sleep(std::time::Duration::from_secs(3));
        let before = changes_seen();

        let other = zbus::blocking::Connection::session().expect("second connection");
        let book = eds::open_source(&other, Kind::AddressBook, "system-address-book").expect("open book");
        let uid = format!("live-changed-{}@barebone", std::process::id());
        let card = format!("BEGIN:VCARD\r\nVERSION:3.0\r\nUID:{uid}\r\nFN:Changed Live\r\nEND:VCARD\r\n");
        let _: Vec<String> = eds::call(&book, "CreateContacts", &(vec![card], 0u32)).expect("create");

        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(10);
        while changes_seen() == before && std::time::Instant::now() < deadline {
            std::thread::sleep(std::time::Duration::from_millis(100));
        }
        assert!(changes_seen() > before, "no contacts.changed reached the view");
        let _: () = eds::call(&book, "RemoveContacts", &(vec![uid], 0u32)).expect("remove");
    }
}
