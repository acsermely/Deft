//! The merged capability catalog (android/app/src/main/assets/agent/bridge-catalog.json), narrowed to this platform.
use crate::types::{self, BridgeError};
use serde_json::{Map, Value};
use std::collections::{BTreeMap, BTreeSet};

const BUILTIN_JSON: &str = include_str!("../../android/app/src/main/assets/agent/bridge-catalog.json");

/// Plain strings are short; file contents and edits can be long, and base64 payloads longer still.
const MAX_STRING: usize = 8192;
const MAX_LONG: usize = 16_000_000;
const LONG_KEYS: [&str; 4] = ["content", "oldText", "newText", "$bytes"];

pub struct Catalog {
    platform: String,
    /// Every capability id in the file, on any platform.
    capabilities: BTreeMap<String, Capability>,
    /// Methods available on this platform only.
    methods: BTreeMap<String, Method>,
    /// Events available on this platform only.
    /// Each with the capability that gates it.
    events: BTreeMap<String, String>,
}

struct Capability {
    summary: String,
}

struct Method {
    /// None = open to every app (net.fetch).
    capability: Option<String>,
    /// (name, type) in catalog order.
    args: Vec<(String, String)>,
}

impl Catalog {
    /// The catalog built into the binary, for `types::PLATFORM`.
    pub fn builtin() -> Self {
        Self::parse(BUILTIN_JSON, types::PLATFORM).expect("the built-in catalog parses")
    }

    pub fn parse(json: &str, platform: &str) -> Result<Self, String> {
        let root: Value = serde_json::from_str(json).map_err(|e| e.to_string())?;
        let caps = root.get("capabilities").and_then(Value::as_object).ok_or("catalog has no capabilities")?;
        let method_specs = root.get("methods").and_then(Value::as_object).ok_or("catalog has no methods")?;
        let event_specs = root.get("events").and_then(Value::as_object).ok_or("catalog has no events")?;

        let mut capabilities = BTreeMap::new();
        let mut methods = BTreeMap::new();
        for (cap_id, cap) in caps {
            let summary = cap.get("summary").and_then(Value::as_str).unwrap_or("").to_string();
            capabilities.insert(cap_id.clone(), Capability { summary });
            for name in names(cap, "methods") {
                let spec = method_specs.get(&name).ok_or_else(|| format!("{cap_id} lists unknown method {name}"))?;
                if listed_on(spec, platform) {
                    methods.entry(name).or_insert(Method { capability: Some(cap_id.clone()), args: args_of(spec) });
                }
            }
        }
        let gated: BTreeSet<String> = caps.values().flat_map(|cap| names(cap, "methods")).collect();
        for (name, spec) in method_specs {
            if !gated.contains(name) && listed_on(spec, platform) {
                methods.insert(name.clone(), Method { capability: None, args: args_of(spec) });
            }
        }

        // An event with its own platforms list is judged by it. One without is judged by its capability:
        // it is there when that capability has a method here, since the event is only sent once the capability is in use.
        let mut events = BTreeMap::new();
        for (cap_id, cap) in caps {
            for name in names(cap, "events") {
                let spec = event_specs.get(&name).ok_or_else(|| format!("{cap_id} lists unknown event {name}"))?;
                let here = if spec.get("platforms").is_some() {
                    listed_on(spec, platform)
                } else {
                    methods.values().any(|m| m.capability.as_ref() == Some(cap_id))
                };
                if here {
                    events.entry(name).or_insert_with(|| cap_id.clone());
                }
            }
        }

        Ok(Self { platform: platform.to_string(), capabilities, methods, events })
    }

    /// Capability ids with at least one method on this platform, sorted.
    pub fn capabilities(&self) -> Vec<String> {
        self.methods.values().filter_map(|m| m.capability.clone()).collect::<BTreeSet<_>>().into_iter().collect()
    }

    pub fn methods(&self) -> Vec<String> {
        self.methods.keys().cloned().collect()
    }

    pub fn events(&self) -> Vec<String> {
        self.events.keys().cloned().collect()
    }

    /// Whether the id is in the catalog at all, on any platform (install accepts those).
    pub fn is_known(&self, capability: &str) -> bool {
        self.capabilities.contains_key(capability)
    }

    /// The capability that gates a method available here; "" = open to every app; None = unsupported method.
    pub fn capability_for(&self, method: &str) -> Option<&str> {
        self.methods.get(method).map(|m| m.capability.as_deref().unwrap_or(""))
    }

    /// The capability an app must hold to hear an event.
    pub fn capability_of_event(&self, event: &str) -> Option<&str> {
        self.events.get(event).map(String::as_str)
    }

    /// With "": the methods open to every app.
    pub fn methods_of(&self, capability: &str) -> Vec<String> {
        self.methods.iter().filter(|(_, m)| m.capability.as_deref().unwrap_or("") == capability).map(|(name, _)| name.clone()).collect()
    }

    pub fn summary(&self, capability: &str) -> &str {
        self.capabilities.get(capability).map_or("", |c| c.summary.as_str())
    }

    /// Checks names, required keys and types of a call's arguments: Err has code `invalid_args`.
    pub fn validate(&self, method: &str, args: &Map<String, Value>) -> Result<(), BridgeError> {
        let invalid = |message: String| BridgeError::new("invalid_args", message);
        let Some(spec) = self.methods.get(method) else {
            return Err(invalid(format!("{method} is not available on {}", self.platform)));
        };
        for key in args.keys() {
            if !spec.args.iter().any(|(name, _)| name == key) {
                let message = if spec.args.is_empty() {
                    format!("{method} takes no arguments, not \"{key}\"")
                } else {
                    let takes: Vec<&str> = spec.args.iter().map(|(name, _)| name.as_str()).collect();
                    format!("{method} has no argument \"{key}\"; it takes {}", takes.join(", "))
                };
                return Err(invalid(message));
            }
        }
        for (name, arg_type) in &spec.args {
            let (ty, required) = match arg_type.strip_suffix('?') {
                Some(ty) => (ty, false),
                None => (arg_type.as_str(), true),
            };
            match args.get(name).filter(|v| !v.is_null()) {
                None if required => return Err(invalid(format!("missing {name}"))),
                None => {}
                Some(value) => {
                    if !matches_type(ty, value) {
                        return Err(invalid(format!("{name} must be {}", describe(ty))));
                    }
                    check_size(name, value)?;
                }
            }
        }
        Ok(())
    }
}

/// (name, type) of each argument.
fn args_of(spec: &Value) -> Vec<(String, String)> {
    let args = spec.get("args").and_then(Value::as_object);
    args.map(|a| a.iter().map(|(k, t)| (k.clone(), t.as_str().unwrap_or("").to_string())).collect()).unwrap_or_default()
}

/// Whether `spec.platforms` lists this platform as true.
fn listed_on(spec: &Value, platform: &str) -> bool {
    spec.get("platforms").and_then(|p| p.get(platform)).and_then(Value::as_bool).unwrap_or(false)
}

fn names(cap: &Value, key: &str) -> Vec<String> {
    cap.get(key).and_then(Value::as_array).map_or_else(Vec::new, |items| {
        items.iter().filter_map(|v| v.as_str().map(String::from)).collect()
    })
}

/// Top level only; a type that is not one of the known forms accepts any value.
fn matches_type(ty: &str, value: &Value) -> bool {
    // Checked first: `{...}[]` is an array even though it starts with `{`.
    if ty.ends_with("[]") {
        return value.is_array();
    }
    if ty.starts_with('{') {
        return value.is_object();
    }
    match ty {
        "string" => value.is_string(),
        "number" => value.is_number(),
        "boolean" => value.is_boolean(),
        "bytes" => value
            .as_object()
            .is_some_and(|o| o.len() == 1 && o.get("$bytes").is_some_and(Value::is_string)),
        _ => true,
    }
}

fn describe(ty: &str) -> &'static str {
    if ty.ends_with("[]") {
        "a list"
    } else if ty.starts_with('{') {
        "an object"
    } else {
        match ty {
            "string" => "a string",
            "number" => "a number",
            "boolean" => "a boolean",
            "bytes" => "bytes",
            _ => "a valid value",
        }
    }
}

/// Walks nested values too; a string inside a list or object takes the limit of the key that holds it.
fn check_size(key: &str, value: &Value) -> Result<(), BridgeError> {
    match value {
        Value::String(s) => {
            let limit = if LONG_KEYS.contains(&key) { MAX_LONG } else { MAX_STRING };
            // Bytes are checked first: a short string never has more characters than bytes.
            if s.len() > limit && s.chars().count() > limit {
                return Err(BridgeError::new("invalid_args", format!("{key} is longer than {limit} characters")));
            }
        }
        Value::Array(items) => {
            for item in items {
                check_size(key, item)?;
            }
        }
        Value::Object(map) => {
            for (k, v) in map {
                check_size(k, v)?;
            }
        }
        _ => {}
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    /// Two capabilities: files is on both platforms (one event has no platforms list), clipboard is Android only.
    const FIXTURE: &str = r#"{
      "capabilities": {
        "files": {"kind": "read", "risk": "high", "methods": ["files.read", "files.write"], "events": ["files.changed", "files.tick"], "summary": "Read files"},
        "clipboard": {"kind": "read", "risk": "low", "methods": ["clipboard.watchStart"], "events": ["clipboard.changed"], "summary": "Clipboard"}
      },
      "methods": {
        "files.read": {"args": {"path": "string", "offset": "number?"}, "returns": "{data}", "platforms": {"android": true, "macos": true}},
        "files.write": {"args": {"path": "string", "content": "string", "data": "bytes?", "list": "{id, title, open?}[]?"}, "returns": "null", "platforms": {"android": true}},
        "clipboard.watchStart": {"args": {}, "returns": "null", "platforms": {"android": true}}
      },
      "events": {
        "files.changed": {"payload": {"path": "string"}, "platforms": {"android": true, "macos": true}},
        "files.tick": {"payload": {}},
        "clipboard.changed": {"payload": {}}
      }
    }"#;

    fn fixture(platform: &str) -> Catalog {
        Catalog::parse(FIXTURE, platform).unwrap()
    }

    /// The error code and message of a failed check; asserts the code is always `invalid_args`.
    fn check(c: &Catalog, method: &str, args: Value) -> Result<(), String> {
        c.validate(method, args.as_object().unwrap()).map_err(|e| {
            assert_eq!(e.code, "invalid_args");
            e.message
        })
    }

    #[test]
    fn builtin_knows_every_capability_and_summary() {
        let c = Catalog::builtin();
        assert!(c.is_known("camera"));
        assert!(!c.is_known("no.such.capability"));
        assert_eq!(c.summary("camera"), "getUserMedia camera");
        assert_eq!(c.summary("no.such.capability"), "");
    }

    #[test]
    fn android_only_methods_are_absent_on_macos() {
        let android = Catalog::parse(BUILTIN_JSON, "android").unwrap();
        assert!(android.methods().contains(&"clipboard.watchStart".to_string()));

        let macos = Catalog::parse(BUILTIN_JSON, "macos").unwrap();
        assert!(!macos.methods().contains(&"sensors.list".to_string()));
        assert_eq!(macos.capability_for("sensors.list"), None);
        assert_eq!(macos.capability_for("net.fetch"), Some(""));
        assert!(macos.is_known("camera"));
    }

    #[test]
    fn platform_narrows_methods_capabilities_and_events() {
        let mac = fixture("macos");
        assert_eq!(mac.methods(), vec!["files.read"]);
        assert_eq!(mac.capabilities(), vec!["files"]);
        assert_eq!(mac.methods_of("files"), vec!["files.read"]);
        assert_eq!(mac.methods_of("clipboard"), Vec::<String>::new());
        assert_eq!(mac.capability_for("files.read"), Some("files"));
        assert_eq!(mac.capability_for("files.write"), None);
        // Event without platforms: its capability has no method on macOS, so it is absent.
        assert_eq!(mac.events(), vec!["files.changed", "files.tick"]);
        assert!(mac.is_known("clipboard"));

        let android = fixture("android");
        assert_eq!(android.methods(), vec!["clipboard.watchStart", "files.read", "files.write"]);
        assert_eq!(android.capabilities(), vec!["clipboard", "files"]);
        assert_eq!(android.events(), vec!["clipboard.changed", "files.changed", "files.tick"]);
    }

    #[test]
    fn parse_rejects_broken_json() {
        assert!(Catalog::parse("{", "macos").is_err());
        assert!(Catalog::parse("{}", "macos").is_err());
    }

    #[test]
    fn validate_refuses_unavailable_methods() {
        let mac = fixture("macos");
        let err = check(&mac, "files.write", json!({})).unwrap_err();
        assert_eq!(err, "files.write is not available on macos");
    }

    #[test]
    fn validate_names_unknown_keys() {
        let mac = fixture("macos");
        assert!(check(&mac, "files.read", json!({"path": "a"})).is_ok());
        assert_eq!(
            check(&mac, "files.read", json!({"path": "a", "bogus": 1})).unwrap_err(),
            "files.read has no argument \"bogus\"; it takes offset, path"
        );

        let android = fixture("android");
        assert_eq!(
            check(&android, "clipboard.watchStart", json!({"x": 1})).unwrap_err(),
            "clipboard.watchStart takes no arguments, not \"x\""
        );
    }

    #[test]
    fn validate_requires_non_optional_keys() {
        let android = fixture("android");
        assert_eq!(check(&android, "files.write", json!({"path": "a"})).unwrap_err(), "missing content");
        assert_eq!(
            check(&android, "files.write", json!({"path": "a", "content": null})).unwrap_err(),
            "missing content"
        );
        // Null is fine for an optional key.
        assert!(check(&android, "files.write", json!({"path": "a", "content": "x", "data": null, "list": null})).is_ok());
    }

    #[test]
    fn validate_checks_scalar_types() {
        let mac = fixture("macos");
        assert_eq!(check(&mac, "files.read", json!({"path": 3})).unwrap_err(), "path must be a string");
        assert_eq!(check(&mac, "files.read", json!({"path": "a", "offset": "1"})).unwrap_err(), "offset must be a number");
    }

    #[test]
    fn validate_checks_bytes() {
        let android = fixture("android");
        let ok = json!({"path": "a", "content": "x", "data": {"$bytes": "AAAA"}});
        assert!(check(&android, "files.write", ok).is_ok());
        let plain = json!({"path": "a", "content": "x", "data": "AAAA"});
        assert_eq!(check(&android, "files.write", plain).unwrap_err(), "data must be bytes");
        let extra = json!({"path": "a", "content": "x", "data": {"$bytes": "AAAA", "x": 1}});
        assert_eq!(check(&android, "files.write", extra).unwrap_err(), "data must be bytes");
    }

    #[test]
    fn validate_checks_arrays_and_optional_arrays() {
        let android = fixture("android");
        assert!(check(&android, "files.write", json!({"path": "a", "content": "x", "list": []})).is_ok());
        assert!(check(&android, "files.write", json!({"path": "a", "content": "x", "list": [{"id": "x"}]})).is_ok());
        assert_eq!(
            check(&android, "files.write", json!({"path": "a", "content": "x", "list": "nope"})).unwrap_err(),
            "list must be a list"
        );
    }

    #[test]
    fn validate_limits_plain_strings_to_8192() {
        let android = fixture("android");
        let long = "a".repeat(8193);
        assert_eq!(
            check(&android, "files.write", json!({"path": long, "content": "x"})).unwrap_err(),
            "path is longer than 8192 characters"
        );
        // Counted in characters, not bytes: 8192 two-byte characters are still fine.
        let exact = "é".repeat(8192);
        assert!(check(&android, "files.write", json!({"path": exact, "content": "x"})).is_ok());
    }

    #[test]
    fn validate_allows_long_content_and_bytes() {
        let android = fixture("android");
        let content = "a".repeat(9000);
        assert!(check(&android, "files.write", json!({"path": "a", "content": content})).is_ok());
        let payload = "A".repeat(9000);
        assert!(check(&android, "files.write", json!({"path": "a", "content": "x", "data": {"$bytes": payload}})).is_ok());
        let too_long = "a".repeat(MAX_LONG + 1);
        assert_eq!(
            check(&android, "files.write", json!({"path": "a", "content": too_long})).unwrap_err(),
            "content is longer than 16000000 characters"
        );
    }
}
