//! apps.webInstalled: which of the websites a page names are installed here (the Store's Open buttons).
use super::Call;
use crate::types::{App, BridgeError, Outcome};
use serde_json::json;

/// A store page's worth, as on Android.
const MAX_ORIGINS: usize = 200;

pub fn invoke(call: &Call, installed: &[App]) -> Outcome {
    if call.method != "apps.webInstalled" {
        return Err(BridgeError::new("unsupported", format!("No apps method {}", call.method)));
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
}
