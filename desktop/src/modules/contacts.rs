//! contacts.*: the macOS Contacts app's cards (peer of ContactsModule.kt), and on Linux the address books that Evolution
//! Data Server holds.
#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
mod vcard;

use super::{confirm_change, Call};
#[cfg(target_os = "macos")]
use super::{int, invalid, text};
use crate::types::{BridgeError, Outcome};
#[cfg(target_os = "macos")]
use serde_json::json;
use serde_json::Value;

pub fn invoke(call: &Call) -> Outcome {
    // Where nothing can run, the user is not asked to confirm a change that will not happen.
    if !cfg!(any(target_os = "macos", target_os = "linux")) {
        return run(call);
    }
    let name = call.args.get("name").and_then(Value::as_str).unwrap_or("");
    match call.method {
        "contacts.create" => confirm_change(call, &format!("Add “{name}” to your contacts?"), "Add")?,
        "contacts.update" => confirm_change(call, "Change one of your contacts?", "Change")?,
        "contacts.delete" => confirm_change(call, "Delete one of your contacts?", "Delete")?,
        _ => {}
    }
    run(call)
}

#[cfg(target_os = "linux")]
fn run(call: &Call) -> Outcome {
    linux::run(call.app.id.as_str(), call.method, call.args)
}

#[cfg(not(target_os = "linux"))]
fn run(call: &Call) -> Outcome {
    mac::run(call)
}

/// The app's page is gone: it hears of no more changes until it asks for contacts again.
#[cfg(target_os = "linux")]
pub fn release(app: &str) {
    linux::release(app);
}

pub fn ask_system() -> Result<(), BridgeError> {
    mac::ask_system()
}

#[cfg(target_os = "macos")]
mod mac {
    use super::*;
    use crate::events;
    use block2::RcBlock;
    use objc2::{rc::Retained, runtime::{Bool, ProtocolObject}, AnyThread};
    use objc2_contacts::*;
    use objc2_foundation::{
        NSArray, NSBundle, NSError, NSMutableCopying, NSNotification, NSNotificationCenter, NSPersonNameComponentsFormatter,
        NSCopying, NSSecureCoding, NSString,
    };
    use std::{cell::RefCell, collections::HashSet, ptr::NonNull, sync::{mpsc, Mutex, Once}, time::Duration};

    type Keys = Retained<NSArray<ProtocolObject<dyn CNKeyDescriptor>>>;

    pub fn ask_system() -> Result<(), BridgeError> {
        open().map(|_| ())
    }

    fn open() -> Result<Retained<CNContactStore>, BridgeError> {
        let store = unsafe { CNContactStore::new() };
        let status = unsafe { CNContactStore::authorizationStatusForEntityType(CNEntityType::Contacts) };
        if status == CNAuthorizationStatus::Authorized || status == CNAuthorizationStatus::Limited {
            return Ok(store);
        }
        // macOS stops a process that asks without saying why in its Info.plist.
        if NSBundle::mainBundle().bundleIdentifier().is_none() {
            return Err(BridgeError::new("unavailable", "Contacts need the Barebone app bundle"));
        }
        let (tx, rx) = mpsc::channel();
        let done = RcBlock::new(move |granted: Bool, _: *mut NSError| {
            let _ = tx.send(granted.as_bool());
        });
        unsafe { store.requestAccessForEntityType_completionHandler(CNEntityType::Contacts, &done) };
        match rx.recv_timeout(Duration::from_secs(120)) {
            Ok(true) => Ok(unsafe { CNContactStore::new() }),
            _ => Err(BridgeError::new(
                "os_permission_missing",
                "Allow this app in System Settings, Privacy & Security, Contacts",
            )),
        }
    }

    pub fn run(call: &Call) -> Outcome {
        let store = open()?;
        watch(&call.app.id);
        match call.method {
            "contacts.list" | "contacts.search" => list(&store, call),
            "contacts.get" => Ok(row(&*find(&store, text(call.args, "id")?)?)),
            "contacts.create" => create(&store, call),
            "contacts.update" => {
                let contact = find(&store, text(call.args, "id")?)?;
                let contact = contact.mutableCopy();
                fill(&contact, call, false);
                save(&store, |request| unsafe { request.updateContact(&contact) })
            }
            "contacts.delete" => {
                let contact = find(&store, text(call.args, "id")?)?.mutableCopy();
                save(&store, |request| unsafe { request.deleteContact(&contact) })
            }
            _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
        }
    }

    /// Tells every app that used contacts in this process about a change made anywhere.
    fn watch(app: &str) {
        static APPS: Mutex<Option<HashSet<String>>> = Mutex::new(None);
        static START: Once = Once::new();
        APPS.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_default().insert(app.into());
        START.call_once(|| {
            let changed = RcBlock::new(|_: NonNull<NSNotification>| {
                let apps = APPS.lock().unwrap_or_else(|e| e.into_inner()).clone().unwrap_or_default();
                apps.iter().for_each(|app| events::emit(app, "contacts.changed", json!({})));
            });
            let observer = unsafe {
                NSNotificationCenter::defaultCenter().addObserverForName_object_queue_usingBlock(
                    Some(CNContactStoreDidChangeNotification), None, None, &changed,
                )
            };
            // For the life of the process.
            std::mem::forget(observer);
        });
    }

    fn keys() -> Keys {
        unsafe {
            let name = CNContactFormatter::descriptorForRequiredKeysForStyle(CNContactFormatterStyle::FullName);
            let mut keys = vec![name];
            for key in [CNContactPhoneNumbersKey, CNContactEmailAddressesKey, CNContactOrganizationNameKey] {
                keys.push(ProtocolObject::from_retained(NSString::from_str(&key.to_string())));
            }
            NSArray::from_retained_slice(&keys)
        }
    }

    fn row(c: &CNContact) -> Value {
        unsafe {
            let org = c.organizationName().to_string();
            let name = CNContactFormatter::stringFromContact_style(c, CNContactFormatterStyle::FullName);
            let phones: Vec<String> = c.phoneNumbers().iter().map(|p| p.value().stringValue().to_string()).collect();
            let emails: Vec<String> = c.emailAddresses().iter().map(|e| e.value().to_string()).collect();
            json!({
                "id": c.identifier().to_string(),
                "name": name.map(|n| n.to_string()).unwrap_or_else(|| org.clone()),
                "phones": phones,
                "emails": emails,
                "org": org,
            })
        }
    }

    fn failed(e: Retained<NSError>) -> BridgeError {
        BridgeError::new("failed", e.localizedDescription().to_string())
    }

    /// The same rule as on Android: the query is part of the name.
    fn list(store: &CNContactStore, call: &Call) -> Outcome {
        let query = call.args.get("query").and_then(Value::as_str).unwrap_or("").trim().to_lowercase();
        let limit = int(call.args, "limit")?.unwrap_or(100).max(0) as usize;
        let rows = RefCell::new(Vec::new());
        let each = RcBlock::new(|c: NonNull<CNContact>, _: NonNull<Bool>| {
            let row = row(unsafe { c.as_ref() });
            if row["name"].as_str().unwrap_or("").to_lowercase().contains(&query) {
                rows.borrow_mut().push(row);
            }
        });
        let mut error = None;
        let done = unsafe {
            let request = CNContactFetchRequest::initWithKeysToFetch(CNContactFetchRequest::alloc(), &keys());
            store.enumerateContactsWithFetchRequest_error_usingBlock(&request, Some(&mut error), &each)
        };
        if !done {
            return Err(error.map_or_else(|| BridgeError::new("failed", "Contacts could not be read"), failed));
        }
        let mut rows = rows.take();
        rows.sort_by_cached_key(|r| r["name"].as_str().unwrap_or("").to_lowercase());
        rows.truncate(limit);
        Ok(Value::Array(rows))
    }

    fn find(store: &CNContactStore, id: &str) -> Result<Retained<CNContact>, BridgeError> {
        unsafe { store.unifiedContactWithIdentifier_keysToFetch_error(&NSString::from_str(id), &keys()) }
            .map_err(|_| invalid("not found"))
    }

    fn save(store: &CNContactStore, change: impl FnOnce(&CNSaveRequest)) -> Outcome {
        let request = unsafe { CNSaveRequest::new() };
        change(&request);
        unsafe { store.executeSaveRequest_error(&request) }.map(|_| Value::Null).map_err(failed)
    }

    fn create(store: &CNContactStore, call: &Call) -> Outcome {
        if text(call.args, "name")?.trim().is_empty() {
            return Err(invalid("name required"));
        }
        let contact = unsafe { CNMutableContact::new() };
        fill(&contact, call, true);
        save(store, |request| unsafe { request.addContact_toContainerWithIdentifier(&contact, None) })?;
        Ok(json!({ "rawContactUri": unsafe { contact.identifier() }.to_string() }))
    }

    /// Sets what the call names. For phones and addresses that is the first one, the one the app was shown first; a blank
    /// one removes it, and the others stay.
    fn fill(contact: &CNMutableContact, call: &Call, new: bool) {
        let given = |key: &str| {
            let value = call.args.get(key).and_then(Value::as_str).map(str::trim);
            value.filter(|v| !new || !v.is_empty())
        };
        unsafe {
            if let Some(name) = given("name").filter(|n| !n.is_empty()) {
                // Splits by the Mac's language: the family name comes first in Hungarian.
                let parts = NSPersonNameComponentsFormatter::new().personNameComponentsFromString(&NSString::from_str(name));
                let empty = NSString::new();
                let of = |part: Option<Retained<NSString>>| part.unwrap_or_else(|| empty.clone());
                match parts {
                    Some(p) => {
                        contact.setNamePrefix(&of(p.namePrefix()));
                        contact.setGivenName(&of(p.givenName()));
                        contact.setMiddleName(&of(p.middleName()));
                        contact.setFamilyName(&of(p.familyName()));
                        contact.setNameSuffix(&of(p.nameSuffix()));
                    }
                    None => contact.setGivenName(&NSString::from_str(name)),
                }
            }
            if let Some(phone) = given("phone") {
                let mut all = contact.phoneNumbers().to_vec();
                let value = CNPhoneNumber::initWithStringValue(CNPhoneNumber::alloc(), &NSString::from_str(phone));
                replace_first(&mut all, &value, CNLabelPhoneNumberMobile, phone.is_empty());
                contact.setPhoneNumbers(&NSArray::from_retained_slice(&all));
            }
            if let Some(email) = given("email") {
                let mut all = contact.emailAddresses().to_vec();
                replace_first(&mut all, &NSString::from_str(email), CNLabelOther, email.is_empty());
                contact.setEmailAddresses(&NSArray::from_retained_slice(&all));
            }
            if let Some(org) = given("org") {
                contact.setOrganizationName(&NSString::from_str(org));
            }
        }
    }

    fn replace_first<T: objc2::Message + NSCopying + NSSecureCoding>(
        all: &mut Vec<Retained<CNLabeledValue<T>>>,
        value: &T,
        label: &NSString,
        remove: bool,
    ) {
        let old = (!all.is_empty()).then(|| all.remove(0));
        if !remove {
            unsafe {
                let kept = old.and_then(|o| o.label());
                all.insert(0, CNLabeledValue::labeledValueWithLabel_value(Some(kept.as_deref().unwrap_or(label)), value));
            }
        }
    }
}

#[cfg(not(target_os = "macos"))]
mod mac {
    use super::*;

    pub fn ask_system() -> Result<(), BridgeError> { Ok(()) }
    // Linux has its own module; this stub only runs where neither platform does.
    #[cfg_attr(target_os = "linux", allow(dead_code))]
    pub fn run(_call: &Call) -> Outcome {
        Err(BridgeError::new("unsupported", "Contacts are not available on this platform yet"))
    }
}
