//! alarms.*: notifications macOS shows at a set time, also when the app is closed. macOS keeps them.
use super::{notifications::mac, text, Call};
use crate::types::{BridgeError, Outcome};
use serde_json::{json, Value};

pub fn invoke(call: &Call) -> Outcome {
    match call.method {
        "alarms.schedule" => {
            let at = call.args.get("triggerAt").and_then(Value::as_f64).unwrap_or(0.0);
            let url = call.args.get("url").and_then(Value::as_str);
            let id = mac::schedule(call, text(call.args, "title")?, text(call.args, "body")?, url, at)?;
            Ok(json!({ "id": id, "exact": true }))
        }
        "alarms.cancel" => {
            mac::unschedule(&call.app.id, text(call.args, "id")?)?;
            Ok(Value::Null)
        }
        "alarms.list" => mac::scheduled(&call.app.id),
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}
