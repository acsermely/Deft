//! media.setMetadata, setState, setActions and release: the app's music in Control Center, and the media keys. On Linux
//! that is an MPRIS player per app (playback/linux.rs).
use super::{invalid, text, Call};
use crate::types::{BridgeError, Outcome};
use base64::{engine::general_purpose::STANDARD, Engine as _};
use serde_json::{json, Value};
use std::io::Read;

#[cfg(target_os = "linux")]
mod linux;
/// The Linux backend has the Mac's function names, so the code below serves both. Its calls can fail; the Mac's cannot.
#[cfg(target_os = "linux")]
use linux as mac;

/// What a platform's call gives back when it has nothing to say: nothing on the Mac, and the result on Linux.
trait Settled {
    fn settled(self) -> Result<(), BridgeError>;
}

impl Settled for () {
    fn settled(self) -> Result<(), BridgeError> {
        Ok(())
    }
}

impl Settled for Result<(), BridgeError> {
    fn settled(self) -> Result<(), BridgeError> {
        self
    }
}

/// Whether the artwork was shown: the Mac takes it as shown, Linux says so.
trait Shown {
    fn artwork(self, asked: bool) -> Result<bool, BridgeError>;
}

impl Shown for () {
    fn artwork(self, asked: bool) -> Result<bool, BridgeError> {
        Ok(asked)
    }
}

impl Shown for Result<bool, BridgeError> {
    fn artwork(self, _: bool) -> Result<bool, BridgeError> {
        self
    }
}

const MAX_ART: usize = 512 * 1024;
const ACTIONS: [&str; 8] = ["play", "pause", "stop", "next", "previous", "seekto", "seekforward", "seekbackward"];

pub fn invoke(call: &Call) -> Outcome {
    let number = |key: &str| call.args.get(key).and_then(Value::as_f64);
    let words = |key: &str| call.args.get(key).and_then(Value::as_str).unwrap_or("").chars().take(256).collect::<String>();
    match call.method {
        "media.setMetadata" => {
            text(call.args, "title")?;
            let art = match call.args.get("artworkUrl").and_then(Value::as_str) {
                Some(url) => artwork(url, &call.app.origin)?,
                None => None,
            };
            let has = art.is_some();
            let seconds = number("durationMs").map(|ms| ms.max(0.0) / 1000.0);
            let shown = mac::metadata(call, words("title"), words("artist"), words("album"), seconds, art).artwork(has)?;
            Ok(json!({ "artwork": shown }))
        }
        "media.setState" => {
            let state = text(call.args, "state")?;
            if !["playing", "paused", "stopped", "none"].contains(&state) {
                return Err(invalid("state must be playing, paused, stopped or none"));
            }
            let rate = number("rate").unwrap_or(1.0);
            if !(rate > 0.0 && rate <= 16.0) {
                return Err(invalid("rate is over 0, up to 16"));
            }
            mac::state(call, state, number("positionMs").map(|ms| ms.max(0.0) / 1000.0), rate).settled()?;
            Ok(Value::Null)
        }
        "media.setActions" => {
            let all = call.args.get("actions").and_then(Value::as_array).cloned().unwrap_or_default();
            let all: Option<Vec<String>> =
                all.iter().map(|a| a.as_str().filter(|a| ACTIONS.contains(a)).map(str::to_string)).collect();
            mac::actions(call, all.ok_or_else(|| invalid(&format!("actions are {}", ACTIONS.join(", "))))?).settled()?;
            Ok(Value::Null)
        }
        "media.release" => {
            release(&call.app.id);
            Ok(Value::Null)
        }
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

pub fn release(app: &str) {
    mac::release(app);
}

/// The image of a data: address or of a file on the app's own origin. None = it did not load.
fn artwork(url: &str, origin: &str) -> Result<Option<Vec<u8>>, BridgeError> {
    let wrong = || invalid("artworkUrl must be on the app's own origin or a data: image, at most 512 KiB");
    if let Some(data) = url.strip_prefix("data:image/") {
        let (kind, data) = data.split_once(";base64,").ok_or_else(wrong)?;
        let image = STANDARD.decode(data).ok().filter(|d| d.len() <= MAX_ART);
        return if ["png", "jpeg", "webp", "gif"].contains(&kind) { image.map(Some).ok_or_else(wrong) } else { Err(wrong()) };
    }
    if url::Url::parse(url).ok().is_none_or(|u| crate::local::origin(&u) != origin) {
        return Err(wrong());
    }
    let agent: ureq::Agent = ureq::Agent::config_builder()
        .timeout_global(Some(std::time::Duration::from_secs(10)))
        .max_redirects(0)
        .build()
        .into();
    let Ok(response) = agent.get(url).call() else { return Ok(None) };
    let mut image = Vec::new();
    let read = response.into_body().into_reader().take(MAX_ART as u64 + 1).read_to_end(&mut image);
    Ok((read.is_ok() && image.len() <= MAX_ART).then_some(image))
}

#[cfg(target_os = "macos")]
mod mac {
    use super::*;
    use crate::events;
    use block2::RcBlock;
    use dispatch2::DispatchQueue;
    use objc2::{rc::Retained, runtime::AnyObject, AnyThread};
    use objc2_app_kit::NSImage;
    use objc2_core_foundation::CGSize;
    use objc2_foundation::{NSData, NSMutableDictionary, NSNumber, NSString};
    use objc2_media_player::*;
    use std::{cell::RefCell, ptr::NonNull};

    /// What Control Center shows. One app per process, except without the Mac app bundles.
    #[derive(Default)]
    struct Now {
        app: String,
        info: Option<Retained<NSMutableDictionary<NSString, AnyObject>>>,
        targets: Vec<(Retained<MPRemoteCommand>, Retained<AnyObject>)>,
    }

    thread_local!(static NOW: RefCell<Now> = RefCell::default());

    fn show(call: &Call, change: impl FnOnce(&NSMutableDictionary<NSString, AnyObject>) + Send + 'static) {
        let app = call.app.id.clone();
        call.ui.on_main(Box::new(move || {
            NOW.with_borrow_mut(|now| {
                now.app = app;
                let info = now.info.get_or_insert_with(NSMutableDictionary::new);
                change(info);
                unsafe { MPNowPlayingInfoCenter::defaultCenter().setNowPlayingInfo(Some(info)) };
            });
        }));
    }

    fn put(info: &NSMutableDictionary<NSString, AnyObject>, key: &NSString, value: &AnyObject) {
        info.insert(key, value);
    }

    pub fn metadata(call: &Call, title: String, artist: String, album: String, seconds: Option<f64>, art: Option<Vec<u8>>) {
        show(call, move |info| unsafe {
            for (key, text) in [
                (MPMediaItemPropertyTitle, title),
                (MPMediaItemPropertyArtist, artist),
                (MPMediaItemPropertyAlbumTitle, album),
            ] {
                put(info, key, &NSString::from_str(&text));
            }
            match seconds {
                Some(seconds) => put(info, MPMediaItemPropertyPlaybackDuration, &NSNumber::new_f64(seconds)),
                None => info.removeObjectForKey(MPMediaItemPropertyPlaybackDuration),
            }
            let image = art.and_then(|a| NSImage::initWithData(NSImage::alloc(), &NSData::with_bytes(&a)));
            match image {
                Some(image) => {
                    let size = image.size();
                    // The block keeps the image for as long as Control Center has the artwork.
                    let give = RcBlock::new(move |_: CGSize| NonNull::from(&*image));
                    let art = MPMediaItemArtwork::initWithBoundsSize_requestHandler(MPMediaItemArtwork::alloc(), size, &give);
                    put(info, MPMediaItemPropertyArtwork, &art);
                }
                None => info.removeObjectForKey(MPMediaItemPropertyArtwork),
            }
        });
    }

    pub fn state(call: &Call, state: &str, position: Option<f64>, rate: f64) {
        let playing = state == "playing";
        let shown = match state {
            "playing" => MPNowPlayingPlaybackState::Playing,
            "paused" => MPNowPlayingPlaybackState::Paused,
            _ => MPNowPlayingPlaybackState::Stopped,
        };
        show(call, move |info| unsafe {
            let speed = if playing { rate } else { 0.0 };
            put(info, MPNowPlayingInfoPropertyPlaybackRate, &NSNumber::new_f64(speed));
            if let Some(position) = position {
                put(info, MPNowPlayingInfoPropertyElapsedPlaybackTime, &NSNumber::new_f64(position));
            }
            MPNowPlayingInfoCenter::defaultCenter().setPlaybackState(shown);
        });
    }

    /// Turns the buttons and media keys on that the page handles, and the others off.
    pub fn actions(call: &Call, names: Vec<String>) {
        let app = call.app.id.clone();
        call.ui.on_main(Box::new(move || {
            NOW.with_borrow_mut(|now| {
                clear(now);
                now.app = app.clone();
                let center = unsafe { MPRemoteCommandCenter::sharedCommandCenter() };
                let has = |name: &str| names.iter().any(|n| n == name);
                unsafe {
                    let mut on = |command: Retained<MPRemoteCommand>, action: &'static str| {
                        let app = app.clone();
                        let handler = RcBlock::new(move |event: NonNull<MPRemoteCommandEvent>| {
                            let to = event.as_ref().downcast_ref::<MPChangePlaybackPositionCommandEvent>();
                            let payload = match to {
                                Some(to) => json!({ "action": action, "seekTime": to.positionTime() }),
                                None => json!({ "action": action }),
                            };
                            events::emit(&app, "media.action", payload);
                            MPRemoteCommandHandlerStatus::Success
                        });
                        command.setEnabled(true);
                        let target = command.addTargetWithHandler(&handler);
                        now.targets.push((command, target));
                    };
                    if has("play") { on(center.playCommand(), "play") }
                    if has("pause") { on(center.pauseCommand(), "pause") }
                    if has("stop") { on(center.stopCommand(), "stop") }
                    if has("next") { on(center.nextTrackCommand(), "next") }
                    if has("previous") { on(center.previousTrackCommand(), "previous") }
                    if has("seekto") { on(Retained::into_super(center.changePlaybackPositionCommand()), "seekto") }
                    if has("seekforward") { on(Retained::into_super(center.skipForwardCommand()), "seekforward") }
                    if has("seekbackward") { on(Retained::into_super(center.skipBackwardCommand()), "seekbackward") }
                    // The play key of a keyboard or headset is one button for both.
                    if has("play") || has("pause") {
                        let (app, play, pause) = (app.clone(), has("play"), has("pause"));
                        let handler = RcBlock::new(move |_: NonNull<MPRemoteCommandEvent>| {
                            let playing =
                                MPNowPlayingInfoCenter::defaultCenter().playbackState() == MPNowPlayingPlaybackState::Playing;
                            let action = if (playing && pause) || !play { "pause" } else { "play" };
                            events::emit(&app, "media.action", json!({ "action": action }));
                            MPRemoteCommandHandlerStatus::Success
                        });
                        let command = center.togglePlayPauseCommand();
                        command.setEnabled(true);
                        let target = command.addTargetWithHandler(&handler);
                        now.targets.push((command, target));
                    }
                }
            });
        }));
    }

    fn clear(now: &mut Now) {
        for (command, target) in now.targets.drain(..) {
            unsafe {
                command.removeTarget(Some(&target));
                command.setEnabled(false);
            }
        }
    }

    /// Also called on the main thread, so it does not wait.
    pub fn release(app: &str) {
        let app = app.to_string();
        DispatchQueue::main().exec_async(move || {
            NOW.with_borrow_mut(|now| {
                if now.app == app {
                    clear(now);
                    now.info = None;
                    unsafe {
                        let center = MPNowPlayingInfoCenter::defaultCenter();
                        center.setNowPlayingInfo(None);
                        center.setPlaybackState(MPNowPlayingPlaybackState::Stopped);
                    }
                    now.app.clear();
                }
            });
        });
    }
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
mod mac {
    use super::*;

    pub fn metadata(_: &Call, _: String, _: String, _: String, _: Option<f64>, _: Option<Vec<u8>>) {}
    pub fn state(_: &Call, _: &str, _: Option<f64>, _: f64) {}
    pub fn actions(_: &Call, _: Vec<String>) {}
    pub fn release(_: &str) {}
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn artwork_is_the_apps_own_or_inline() {
        let own = "https://a.example";
        assert_eq!(artwork("data:image/png;base64,AAAA", own).unwrap(), Some(vec![0, 0, 0]));
        for bad in ["data:image/svg+xml;base64,AAAA", "data:text/html;base64,AAAA", "https://b.example/x.png", "file:///etc/hosts", "x"] {
            assert_eq!(artwork(bad, own).unwrap_err().code, "invalid_args", "{bad}");
        }
    }
}
