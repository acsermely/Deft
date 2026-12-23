//! keystore.*: keys a page can use but never read. Each app has one item in the system keystore (the Keychain on macOS,
//! the Secret Service on Linux): a JSON object of alias to key: base64,
//! with [`EC`] in front for a P-256 private key.
use super::{bytes, invalid, wire, Call};
use crate::types::{App, BridgeError, Outcome};
use aes_gcm::{aead::Aead, Aes256Gcm, KeyInit, Nonce};
use base64::{engine::general_purpose::STANDARD, Engine as _};
use p256::{ecdsa::{signature::Signer, Signature, SigningKey}, pkcs8::EncodePublicKey};
use serde_json::{json, Map, Value};
use std::{collections::BTreeMap, sync::Mutex};

const MAX_KEYS: usize = 100;

const EC: &str = "p256:";

type Keys = BTreeMap<String, String>;

/// One change at a time, so two calls cannot overwrite each other's keys.
static CHANGE: Mutex<()> = Mutex::new(());

pub fn invoke(call: &Call) -> Outcome {
    // The question is asked before the lock: the person may take a while to answer, and other calls must not wait.
    if call.method == "keystore.delete" {
        let alias = alias_of(call.args)?;
        // Gone for good, with everything encrypted by it, so it is confirmed every time.
        let question = format!("Delete the key “{alias}”? What it protects can no longer be read.");
        if !call.ui.confirm(call.app, &question, "Delete") {
            return Err(BridgeError::new("denied", "User denied this action"));
        }
    }
    let _turn = CHANGE.lock().unwrap_or_else(|e| e.into_inner());
    let mut keys = keychain::load(&call.app.id)?;
    let before = keys.len();
    let out = run(call.method, call.args, &mut keys)?;
    if keys.len() != before {
        keychain::save(&call.app.id, &keys)?;
    }
    Ok(out)
}

/// Removes every key of an uninstalled app.
pub fn forget(app: &App) {
    keychain::forget(&app.id);
}

fn run(method: &str, args: &Map<String, Value>, keys: &mut Keys) -> Outcome {
    match method {
        "keystore.list" => Ok(json!(keys.keys().collect::<Vec<_>>())),
        "keystore.generate" => generate(args, keys),
        "keystore.encrypt" => {
            let cipher = cipher(args, keys)?;
            let iv = random::<12>()?;
            let sealed = cipher
                .encrypt(Nonce::from_slice(&iv), bytes(args, "data")?.as_slice())
                .map_err(|_| BridgeError::new("failed", "The key could not be used"))?;
            Ok(json!({ "iv": wire(&iv), "ciphertext": wire(&sealed) }))
        }
        "keystore.decrypt" => {
            let cipher = cipher(args, keys)?;
            let iv = bytes(args, "iv")?;
            if iv.len() != 12 {
                return Err(invalid("iv must be 12 bytes"));
            }
            let plain = cipher
                .decrypt(Nonce::from_slice(&iv), bytes(args, "ciphertext")?.as_slice())
                .map_err(|_| invalid("The data does not match this key"))?;
            Ok(json!({ "data": wire(&plain) }))
        }
        "keystore.sign" => {
            let alias = alias_of(args)?;
            let stored = keys.get(alias).ok_or_else(|| no_key(alias))?;
            let key = stored.strip_prefix(EC).ok_or_else(|| invalid("This key encrypts; it can't sign"))?;
            let key = STANDARD.decode(key).ok().and_then(|k| SigningKey::from_slice(&k).ok());
            let key = key.ok_or_else(|| BridgeError::new("failed", "The stored key is damaged"))?;
            let signature: Signature = key.sign(&bytes(args, "data")?);
            Ok(json!({ "signature": wire(signature.to_der().as_bytes()) }))
        }
        "keystore.delete" => {
            let alias = alias_of(args)?;
            keys.remove(alias).map(|_| Value::Null).ok_or_else(|| no_key(alias))
        }
        _ => Err(BridgeError::new("unsupported", format!("No keystore method {method}"))),
    }
}

fn generate(args: &Map<String, Value>, keys: &mut Keys) -> Outcome {
    let alias = alias_of(args)?;
    let ec = match args.get("alg").and_then(Value::as_str) {
        Some("AES_256") => false,
        Some("EC_P256") => true,
        _ => return Err(invalid("alg must be EC_P256 or AES_256")),
    };
    // Refused, not ignored: the app would believe the key is locked.
    if args.get("requireBiometric").is_some_and(|v| v != &json!(false)) || args.contains_key("validitySeconds") {
        return Err(BridgeError::new("unsupported", "Keys locked by a fingerprint are not on the desktop yet"));
    }
    if keys.contains_key(alias) {
        return Err(BridgeError::new("in_use", format!("A key named {alias} already exists")));
    }
    if keys.len() >= MAX_KEYS {
        return Err(BridgeError::new("failed", "This app has too many keys"));
    }
    if !ec {
        keys.insert(alias.into(), STANDARD.encode(random::<32>()?));
        return Ok(json!({ "alias": alias }));
    }
    let failed = || BridgeError::new("failed", "The key could not be made");
    // A random number outside the curve's range is refused; the odds are about 1 in 2^32.
    let key = SigningKey::from_slice(&random::<32>()?).map_err(|_| failed())?;
    let public = key.verifying_key().to_public_key_der().map_err(|_| failed())?;
    keys.insert(alias.into(), format!("{EC}{}", STANDARD.encode(key.to_bytes())));
    Ok(json!({ "alias": alias, "publicKeySpki": wire(public.as_bytes()) }))
}

fn cipher(args: &Map<String, Value>, keys: &Keys) -> Result<Aes256Gcm, BridgeError> {
    let alias = alias_of(args)?;
    let stored = keys.get(alias).ok_or_else(|| no_key(alias))?;
    if stored.starts_with(EC) {
        return Err(invalid("This key signs; it can't encrypt"));
    }
    let key = STANDARD.decode(stored).unwrap_or_default();
    Aes256Gcm::new_from_slice(&key).map_err(|_| BridgeError::new("failed", "The stored key is damaged"))
}

fn alias_of(args: &Map<String, Value>) -> Result<&str, BridgeError> {
    args.get("alias")
        .and_then(Value::as_str)
        .filter(|a| (1..=64).contains(&a.len()) && a.bytes().all(|b| b.is_ascii_alphanumeric() || b"_-".contains(&b)))
        .ok_or_else(|| invalid("alias must be 1 to 64 letters, digits, _ or -"))
}

fn random<const N: usize>() -> Result<[u8; N], BridgeError> {
    let mut out = [0u8; N];
    getrandom::fill(&mut out).map_err(|_| BridgeError::new("failed", "No random numbers"))?;
    Ok(out)
}

fn no_key(alias: &str) -> BridgeError {
    invalid(&format!("No key named {alias}"))
}

#[cfg(target_os = "macos")]
mod keychain {
    use super::{BridgeError, Keys};
    use security_framework::passwords::{delete_generic_password, get_generic_password, set_generic_password};

    const SERVICE: &str = "app.barebone.desktop.keys";
    /// errSecItemNotFound
    const NOT_FOUND: i32 = -25300;

    /// No item = no keys. Any other failure is an error: an empty answer would make the app replace its key.
    pub fn load(app: &str) -> Result<Keys, BridgeError> {
        match get_generic_password(SERVICE, app) {
            Ok(text) => serde_json::from_slice(&text).map_err(|_| BridgeError::new("failed", "The stored keys are damaged")),
            Err(e) if e.code() == NOT_FOUND => Ok(Keys::new()),
            Err(_) => Err(BridgeError::new("unavailable", "The Keychain did not give Barebone its keys")),
        }
    }

    pub fn save(app: &str, keys: &Keys) -> Result<(), BridgeError> {
        let text = serde_json::to_vec(keys).unwrap_or_default();
        set_generic_password(SERVICE, app, &text)
            .map_err(|_| BridgeError::new("failed", "The Keychain did not save the key"))
    }

    pub fn forget(app: &str) {
        let _ = delete_generic_password(SERVICE, app);
    }
}

/// Linux: the Secret Service (GNOME Keyring, KeePassXC, KWallet) in its default collection, one item per app. The
/// session is encrypted, so the secret never crosses the bus in clear text.
#[cfg(target_os = "linux")]
mod keychain {
    use super::{BridgeError, Keys};
    use secret_service::{blocking::SecretService, EncryptionType, Error};
    use std::{collections::HashMap, sync::mpsc, time::Duration};

    const SERVICE: &str = "app.barebone.desktop.keys";
    /// Unlocking can wait for the person to type a password, so this is longer than a plain bus call would take.
    const WAIT: Duration = Duration::from_secs(120);

    /// Runs the steps on a helper thread: a keyring that never answers is an error, not a hung worker.
    fn timed<T: Send + 'static>(
        step: impl FnOnce() -> Result<T, BridgeError> + Send + 'static,
    ) -> Result<T, BridgeError> {
        let (tx, rx) = mpsc::channel();
        std::thread::spawn(move || {
            let _ = tx.send(step());
        });
        rx.recv_timeout(WAIT).map_err(|_| BridgeError::new("failed", "The keyring did not answer in time"))?
    }

    fn service<'a>() -> Result<SecretService<'a>, BridgeError> {
        SecretService::connect(EncryptionType::Dh).map_err(|e| match e {
            Error::Unavailable | Error::Zbus(_) | Error::ZbusFdo(_) => {
                BridgeError::new("unavailable", "No keyring is running for this session")
            }
            other => refused(other),
        })
    }

    /// A dismissed unlock is the person's answer; anything else is the keyring failing.
    fn refused(e: Error) -> BridgeError {
        match e {
            Error::Prompt | Error::PromptDisconnected => BridgeError::new("denied", "The keyring unlock was dismissed"),
            _ => BridgeError::new("failed", "The keyring refused the request"),
        }
    }

    fn attributes(app: &str) -> HashMap<&str, &str> {
        HashMap::from([("service", SERVICE), ("app", app)])
    }

    /// No item = no keys. Any other failure is an error: an empty answer would make the app replace its key.
    pub fn load(app: &str) -> Result<Keys, BridgeError> {
        let app = app.to_string();
        timed(move || {
            let keyring = service()?;
            let collection = keyring.get_default_collection().map_err(refused)?;
            let Some(item) = collection.search_items(attributes(&app)).map_err(refused)?.into_iter().next() else {
                return Ok(Keys::new());
            };
            item.ensure_unlocked().map_err(refused)?;
            let secret = item.get_secret().map_err(refused)?;
            serde_json::from_slice(&secret).map_err(|_| BridgeError::new("failed", "The stored keys are damaged"))
        })
    }

    /// Replaces the app's item; the attributes name it, so there is only ever one.
    pub fn save(app: &str, keys: &Keys) -> Result<(), BridgeError> {
        let app = app.to_string();
        let text = serde_json::to_vec(keys).map_err(|_| BridgeError::new("failed", "The keys could not be stored"))?;
        timed(move || {
            let keyring = service()?;
            let collection = keyring.get_default_collection().map_err(refused)?;
            collection.ensure_unlocked().map_err(refused)?;
            let label = format!("Barebone keys for {app}");
            collection.create_item(&label, attributes(&app), &text, true, "application/json").map_err(refused)?;
            Ok(())
        })
    }

    /// Removes every item of an uninstalled app. Called on the main thread, so it does not wait for the keyring.
    pub fn forget(app: &str) {
        let app = app.to_string();
        std::thread::spawn(move || {
            let Ok(keyring) = service() else { return };
            if let Ok(found) = keyring.search_items(attributes(&app)) {
                for item in found.unlocked.iter().chain(found.locked.iter()) {
                    let _ = item.delete();
                }
            }
        });
    }
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
mod keychain {
    use super::{BridgeError, Keys};

    pub fn load(_app: &str) -> Result<Keys, BridgeError> {
        Err(BridgeError::new("unsupported", "Keys are not stored on this system"))
    }
    pub fn save(_app: &str, _keys: &Keys) -> Result<(), BridgeError> {
        Err(BridgeError::new("unsupported", "Keys are not stored on this system"))
    }
    pub fn forget(_app: &str) {}
}

#[cfg(test)]
mod tests {
    use super::*;

    fn args(v: Value) -> Map<String, Value> {
        v.as_object().unwrap().clone()
    }

    #[test]
    fn a_secret_survives_only_with_its_own_key() {
        let mut keys = Keys::new();
        for alias in ["a", "b"] {
            run("keystore.generate", &args(json!({"alias": alias, "alg": "AES_256"})), &mut keys).unwrap();
        }
        let sealed = run("keystore.encrypt", &args(json!({"alias": "a", "data": wire(b"hi")})), &mut keys).unwrap();
        let mut open = args(json!({"alias": "a", "iv": sealed["iv"], "ciphertext": sealed["ciphertext"]}));
        assert_eq!(run("keystore.decrypt", &open, &mut keys).unwrap()["data"], wire(b"hi"));
        open.insert("alias".into(), json!("b"));
        assert_eq!(run("keystore.decrypt", &open, &mut keys).unwrap_err().code, "invalid_args");
        assert_eq!(run("keystore.list", &Map::new(), &mut keys).unwrap(), json!(["a", "b"]));
        run("keystore.delete", &args(json!({"alias": "a"})), &mut keys).unwrap();
        assert_eq!(run("keystore.list", &Map::new(), &mut keys).unwrap(), json!(["b"]));
    }

    #[test]
    fn what_it_cannot_do_is_refused() {
        let mut keys = Keys::new();
        let mut code = |v: Value| run("keystore.generate", &args(v), &mut keys).err().map(|e| e.code);
        assert_eq!(code(json!({"alias": "../x", "alg": "AES_256"})), Some("invalid_args"));
        assert_eq!(code(json!({"alias": "x", "alg": "AES_256", "requireBiometric": true})), Some("unsupported"));
        assert_eq!(code(json!({"alias": "x", "alg": "AES_256"})), None);
        assert_eq!(code(json!({"alias": "x", "alg": "AES_256"})), Some("in_use"));
    }

    #[test]
    fn signatures_match_the_public_key() {
        use p256::{ecdsa::{signature::Verifier, VerifyingKey}, pkcs8::DecodePublicKey};
        let mut keys = Keys::new();
        let made = run("keystore.generate", &args(json!({"alias": "s", "alg": "EC_P256"})), &mut keys).unwrap();
        let public = VerifyingKey::from_public_key_der(&bytes(made.as_object().unwrap(), "publicKeySpki").unwrap()).unwrap();
        let input = args(json!({"alias": "s", "data": wire(b"hello")}));
        let out = run("keystore.sign", &input, &mut keys).unwrap();
        let signature = Signature::from_der(&bytes(out.as_object().unwrap(), "signature").unwrap()).unwrap();
        assert!(public.verify(b"hello", &signature).is_ok() && public.verify(b"other", &signature).is_err());
        assert_eq!(run("keystore.encrypt", &input, &mut keys).unwrap_err().code, "invalid_args");
        run("keystore.generate", &args(json!({"alias": "a", "alg": "AES_256"})), &mut keys).unwrap();
        let input = args(json!({"alias": "a", "data": wire(b"hello")}));
        assert_eq!(run("keystore.sign", &input, &mut keys).unwrap_err().code, "invalid_args");
    }
}

/// Live tests of the system keystore. They write one item named for a test app and delete it again.
#[cfg(all(test, target_os = "linux"))]
mod live {
    use super::*;

    #[test]
    #[ignore = "uses the Secret Service on the session bus; writes a test item and deletes it"]
    fn keys_are_stored_read_back_and_forgotten() {
        let app = "barebone-live-test";
        let keys = Keys::from([("k".to_string(), "c2VjcmV0".to_string())]);
        keychain::forget(app);
        // forget runs on its own thread: wait for it, or it could delete the item saved below.
        std::thread::sleep(std::time::Duration::from_millis(1500));
        keychain::save(app, &keys).expect("the keyring saves the keys");
        assert_eq!(keychain::load(app).expect("the keyring gives them back"), keys);
        keychain::forget(app);
        // forget runs on its own thread, so give it a moment before asking again.
        std::thread::sleep(std::time::Duration::from_millis(1500));
        assert_eq!(keychain::load(app).expect("no item is not an error"), Keys::new());
    }
}
