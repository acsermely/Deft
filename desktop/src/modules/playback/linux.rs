//! The media controls on Linux: one MPRIS player per app, on a connection of its own, as
//! `org.mpris.MediaPlayer2.barebone.w<id>`. The desktop's media panel and the keyboard's media keys talk to it. It is
//! on the bus while the app has a state other than `none`, and the page hears of each control it set.
use crate::{
    events, launchers,
    modules::{invalid, Call},
    store::write_private,
    types::{App, BridgeError},
};
use serde_json::json;
use std::{
    collections::HashMap,
    env,
    path::PathBuf,
    sync::{atomic::{AtomicU64, Ordering}, Arc, Mutex, MutexGuard},
    time::Instant,
};
use zbus::{
    blocking::{connection::Builder, Connection},
    zvariant::{ObjectPath, OwnedValue, Value},
};

const PATH: &str = "/org/mpris/MediaPlayer2";
const ROOT: &str = "org.mpris.MediaPlayer2";
const PLAYER: &str = "org.mpris.MediaPlayer2.Player";

/// What one app's player shows. Shared between its connection (which reads it) and the page's calls (which write it).
#[derive(Default)]
struct Shared {
    app: String,
    identity: String,
    status: &'static str,
    rate: f64,
    /// The position in microseconds when `since` was taken; while playing it moves on at `rate`.
    base_us: i64,
    since: Option<Instant>,
    meta: Option<Meta>,
    /// The actions the page handles, as the page named them.
    actions: Vec<String>,
    /// The artwork's file in the runtime folder, removed when it is replaced.
    art: Option<PathBuf>,
}

struct Meta {
    track: String,
    title: String,
    artist: Vec<String>,
    album: String,
    length_us: Option<i64>,
    art_url: Option<String>,
}

impl Shared {
    fn has(&self, action: &str) -> bool {
        self.actions.iter().any(|a| a == action)
    }

    /// Where playback is now, in microseconds.
    fn position_us(&self) -> i64 {
        let moved = match (self.status, self.since) {
            ("Playing", Some(since)) => (since.elapsed().as_secs_f64() * 1e6 * self.rate) as i64,
            _ => 0,
        };
        (self.base_us + moved).max(0)
    }

    /// Takes the position as the base for what comes next.
    fn rebase(&mut self, to_us: i64) {
        self.base_us = to_us;
        self.since = Some(Instant::now());
    }

    fn metadata(&self) -> HashMap<String, OwnedValue> {
        let mut map = HashMap::new();
        let Some(meta) = &self.meta else { return map };
        let mut put = |key: &str, value: Value<'_>| {
            if let Ok(owned) = OwnedValue::try_from(value) {
                map.insert(key.to_string(), owned);
            }
        };
        if let Ok(track) = ObjectPath::try_from(meta.track.as_str()) {
            put("mpris:trackid", Value::from(track));
        }
        put("xesam:title", Value::from(meta.title.as_str()));
        if !meta.artist.is_empty() {
            put("xesam:artist", Value::from(meta.artist.clone()));
        }
        if !meta.album.is_empty() {
            put("xesam:album", Value::from(meta.album.as_str()));
        }
        if let Some(length) = meta.length_us {
            put("mpris:length", Value::from(length));
        }
        if let Some(url) = &meta.art_url {
            put("mpris:artUrl", Value::from(url.as_str()));
        }
        map
    }
}

/// The player's interface for the desktop: it reads `Shared` and sends the page what the user asked for.
struct Player {
    shared: Arc<Mutex<Shared>>,
}

impl Player {
    fn lock(&self) -> MutexGuard<'_, Shared> {
        lock(&self.shared)
    }

    /// Sends `action` to the page, if the page set it. Anything else is ignored, as a player with no such button would.
    fn send(&self, action: &str, seek_to_secs: Option<f64>) {
        let (app, allowed) = {
            let shared = self.lock();
            (shared.app.clone(), shared.has(action))
        };
        if !allowed {
            return;
        }
        let payload = match seek_to_secs {
            Some(seconds) => json!({ "action": action, "seekTime": seconds }),
            None => json!({ "action": action }),
        };
        events::emit(&app, "media.action", payload);
    }
}

#[zbus::interface(name = "org.mpris.MediaPlayer2.Player")]
impl Player {
    #[zbus(property)]
    fn playback_status(&self) -> String {
        self.lock().status.to_string()
    }

    #[zbus(property)]
    fn rate(&self) -> f64 {
        self.lock().rate
    }

    /// The rate is the page's, so the desktop can't change it: the limits are the rate itself.
    #[zbus(property)]
    fn minimum_rate(&self) -> f64 {
        self.lock().rate
    }

    #[zbus(property)]
    fn maximum_rate(&self) -> f64 {
        self.lock().rate
    }

    #[zbus(property)]
    fn metadata(&self) -> HashMap<String, OwnedValue> {
        self.lock().metadata()
    }

    #[zbus(property)]
    fn position(&self) -> i64 {
        self.lock().position_us()
    }

    #[zbus(property)]
    fn can_go_next(&self) -> bool {
        self.lock().has("next")
    }

    #[zbus(property)]
    fn can_go_previous(&self) -> bool {
        self.lock().has("previous")
    }

    #[zbus(property)]
    fn can_play(&self) -> bool {
        let shared = self.lock();
        shared.has("play") || shared.has("pause")
    }

    #[zbus(property)]
    fn can_pause(&self) -> bool {
        self.lock().has("pause")
    }

    #[zbus(property)]
    fn can_seek(&self) -> bool {
        let shared = self.lock();
        shared.has("seekto") || shared.has("seekforward") || shared.has("seekbackward")
    }

    #[zbus(property)]
    fn can_control(&self) -> bool {
        true
    }

    fn next(&self) {
        self.send("next", None);
    }

    fn previous(&self) {
        self.send("previous", None);
    }

    fn pause(&self) {
        self.send("pause", None);
    }

    fn play(&self) {
        self.send("play", None);
    }

    fn stop(&self) {
        self.send("stop", None);
    }

    /// Play when stopped or paused, pause when playing: a button that does not know the page's state would guess.
    fn play_pause(&self) {
        let (playing, pause, play) = {
            let shared = self.lock();
            (shared.status == "Playing", shared.has("pause"), shared.has("play"))
        };
        if (playing && pause) || !play {
            self.send("pause", None);
        } else {
            self.send("play", None);
        }
    }

    /// A relative seek: a forward or back action when the page has one for it, else a jump to the new place.
    fn seek(&self, offset: i64) {
        let (forward, backward, to) = {
            let shared = self.lock();
            (shared.has("seekforward"), shared.has("seekbackward"), shared.has("seekto"))
        };
        if offset > 0 && forward {
            self.send("seekforward", None);
        } else if offset < 0 && backward {
            self.send("seekbackward", None);
        } else if to {
            let target = self.lock().position_us().saturating_add(offset).max(0);
            self.send("seekto", Some(target as f64 / 1e6));
        }
    }

    /// An absolute seek to `position` (microseconds), if it is on the track the page is playing.
    fn set_position(&self, track_id: ObjectPath<'_>, position: i64) {
        let on_track = {
            let shared = self.lock();
            shared.meta.as_ref().is_some_and(|m| m.track == track_id.as_str())
                && shared.meta.as_ref().and_then(|m| m.length_us).is_none_or(|len| position <= len)
        };
        if on_track && position >= 0 {
            self.send("seekto", Some(position as f64 / 1e6));
        }
    }
}

/// The application's own interface: it can bring the window forward, and it cannot quit (the page has no such action).
struct Root {
    shared: Arc<Mutex<Shared>>,
}

#[zbus::interface(name = "org.mpris.MediaPlayer2")]
impl Root {
    fn raise(&self) {
        let app = lock(&self.shared).app.clone();
        events::show(&app);
    }

    fn quit(&self) -> zbus::fdo::Result<()> {
        Err(zbus::fdo::Error::NotSupported("The window closes from the app's own window".into()))
    }

    #[zbus(property)]
    fn can_quit(&self) -> bool {
        false
    }

    #[zbus(property)]
    fn can_raise(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn has_track_list(&self) -> bool {
        false
    }

    #[zbus(property)]
    fn identity(&self) -> String {
        lock(&self.shared).identity.clone()
    }

    #[zbus(property)]
    fn desktop_entry(&self) -> String {
        launchers::desktop_id(&lock(&self.shared).app)
    }

    #[zbus(property)]
    fn supported_uri_schemes(&self) -> Vec<String> {
        vec![]
    }

    #[zbus(property)]
    fn supported_mime_types(&self) -> Vec<String> {
        vec![]
    }
}

/// One app's player: its state, and its connection while it is on the bus.
#[derive(Default)]
struct Entry {
    shared: Arc<Mutex<Shared>>,
    connection: Option<Connection>,
}

static ENTRIES: Mutex<Option<HashMap<String, Entry>>> = Mutex::new(None);
static TRACKS: AtomicU64 = AtomicU64::new(0);

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

/// The app's shared state, made when it is first needed. Its identity is the app's name as the page's call sees it.
fn shared_for(app: &App) -> Arc<Mutex<Shared>> {
    let mut entries = lock(&ENTRIES);
    let entry = entries.get_or_insert_with(HashMap::new).entry(app.id.clone()).or_default();
    {
        let mut shared = lock(&entry.shared);
        shared.app = app.id.clone();
        shared.identity = app.name.clone();
    }
    entry.shared.clone()
}

/// Puts the app's player on the bus, with its own name, if it is not there yet.
fn export(app: &str, shared: &Arc<Mutex<Shared>>) -> Result<Connection, BridgeError> {
    if app.is_empty() || !app.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(invalid("The app has no id that a media name can carry"));
    }
    let name = format!("{ROOT}.barebone.w{app}");
    let root = Root { shared: shared.clone() };
    let player = Player { shared: shared.clone() };
    Builder::session()
        .and_then(|b| b.name(name.as_str()))
        .and_then(|b| b.serve_at(PATH, root))
        .and_then(|b| b.serve_at(PATH, player))
        .and_then(|b| b.build())
        .map_err(|_| BridgeError::new("unavailable", "The desktop has no session bus for media controls"))
}

/// Tells the desktop which of the player's properties changed. Sent to the bus with the player's own name.
fn changed(connection: &Connection, shared: &Shared) {
    let mut props: HashMap<&str, Value<'_>> = HashMap::new();
    let status = shared.status.to_string();
    props.insert("PlaybackStatus", Value::from(status));
    props.insert("Rate", Value::from(shared.rate));
    props.insert("MinimumRate", Value::from(shared.rate));
    props.insert("MaximumRate", Value::from(shared.rate));
    props.insert("Metadata", Value::from(shared.metadata()));
    props.insert("CanGoNext", Value::from(shared.has("next")));
    props.insert("CanGoPrevious", Value::from(shared.has("previous")));
    props.insert("CanPlay", Value::from(shared.has("play") || shared.has("pause")));
    props.insert("CanPause", Value::from(shared.has("pause")));
    props.insert(
        "CanSeek",
        Value::from(shared.has("seekto") || shared.has("seekforward") || shared.has("seekbackward")),
    );
    let body = (PLAYER, props, Vec::<&str>::new());
    let _ = connection.emit_signal(None::<&str>, PATH, "org.freedesktop.DBus.Properties", "PropertiesChanged", &body);
}

/// Tells the desktop of a change, when the player is on the bus.
fn announce(app: &str) {
    let entries = lock(&ENTRIES);
    let Some(entry) = entries.as_ref().and_then(|e| e.get(app)) else { return };
    if let Some(connection) = &entry.connection {
        changed(connection, &lock(&entry.shared));
    }
}

/// Writes the artwork to a private file in the runtime folder (gone at logout), and says what it is. None when the
/// bytes are no known image or there is no runtime folder.
fn save_art(app: &str, bytes: &[u8]) -> Option<PathBuf> {
    let ext = match bytes {
        [0x89, b'P', b'N', b'G', ..] => "png",
        [0xFF, 0xD8, 0xFF, ..] => "jpg",
        [b'R', b'I', b'F', b'F', _, _, _, _, b'W', b'E', b'B', b'P', ..] => "webp",
        [b'G', b'I', b'F', b'8', ..] => "gif",
        _ => return None,
    };
    let dir = PathBuf::from(env::var_os("XDG_RUNTIME_DIR")?);
    if !dir.is_absolute() {
        return None;
    }
    let path = dir.join(format!("barebone-art-{app}-{}.{ext}", TRACKS.fetch_add(1, Ordering::Relaxed)));
    write_private(&path, bytes).ok()?;
    Some(path)
}

fn remove_art(path: Option<PathBuf>) {
    if let Some(path) = path {
        let _ = std::fs::remove_file(path);
    }
}

/// The track's details. Returns whether its artwork is shown.
pub fn metadata(
    call: &Call,
    title: String,
    artist: String,
    album: String,
    seconds: Option<f64>,
    art: Option<Vec<u8>>,
) -> Result<bool, BridgeError> {
    metadata_of(call.app, title, artist, album, seconds, art)
}

fn metadata_of(
    app_of: &App,
    title: String,
    artist: String,
    album: String,
    seconds: Option<f64>,
    art: Option<Vec<u8>>,
) -> Result<bool, BridgeError> {
    let shared = shared_for(app_of);
    let app = app_of.id.clone();
    let saved = art.as_deref().and_then(|bytes| save_art(&app, bytes));
    let art_url = saved.as_ref().and_then(|p| url::Url::from_file_path(p).ok()).map(|u| u.to_string());
    let old = {
        let mut state = lock(&shared);
        let track = TRACKS.fetch_add(1, Ordering::Relaxed);
        state.meta = Some(Meta {
            track: format!("/org/mpris/MediaPlayer2/Track/{track}"),
            title,
            artist: if artist.is_empty() { vec![] } else { vec![artist] },
            album,
            length_us: seconds.map(|s| (s * 1e6) as i64),
            art_url: art_url.clone(),
        });
        std::mem::replace(&mut state.art, saved.clone())
    };
    remove_art(old);
    announce(&app);
    Ok(art_url.is_some())
}

/// The playback state: `playing`, `paused`, `stopped`, or `none` to leave the bus.
pub fn state(call: &Call, state: &str, position: Option<f64>, rate: f64) -> Result<(), BridgeError> {
    state_of(call.app, state, position, rate)
}

fn state_of(app_of: &App, state: &str, position: Option<f64>, rate: f64) -> Result<(), BridgeError> {
    let shared = shared_for(app_of);
    let app = app_of.id.clone();
    {
        let mut now = lock(&shared);
        let here = now.position_us();
        now.rebase(position.map_or(here, |s| (s * 1e6) as i64));
        now.rate = rate;
        now.status = match state {
            "playing" => "Playing",
            "paused" => "Paused",
            _ => "Stopped",
        };
    }
    if state == "none" {
        let removed = lock(&ENTRIES).as_mut().and_then(|e| e.get_mut(&app)).and_then(|e| e.connection.take());
        drop(removed);
        return Ok(());
    }
    {
        let mut entries = lock(&ENTRIES);
        let entry = entries.get_or_insert_with(HashMap::new).entry(app.clone()).or_default();
        if entry.connection.is_none() {
            entry.connection = Some(export(&app, &shared)?);
        }
    }
    announce(&app);
    Ok(())
}

/// Which actions the page handles. The desktop's buttons follow.
pub fn actions(call: &Call, names: Vec<String>) -> Result<(), BridgeError> {
    actions_of(call.app, names)
}

fn actions_of(app_of: &App, names: Vec<String>) -> Result<(), BridgeError> {
    let shared = shared_for(app_of);
    lock(&shared).actions = names;
    announce(&app_of.id);
    Ok(())
}

/// Takes the app's player off the bus and removes its artwork. Safe to call more than once.
pub fn release(app: &str) {
    let removed = lock(&ENTRIES).as_mut().and_then(|entries| entries.remove(app));
    if let Some(entry) = removed {
        let art = lock(&entry.shared).art.take();
        drop(entry.connection);
        remove_art(art);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn app(id: &str) -> App {
        App {
            id: id.into(),
            name: "Live test app".into(),
            start_url: "https://example.invalid/".into(),
            scope: "https://example.invalid/".into(),
            origin: "https://example.invalid".into(),
            capabilities: vec![],
        }
    }

    /// Needs a session bus. Puts a player on the bus, reads its properties back over D-Bus, and takes it off.
    #[test]
    #[ignore = "needs a session bus; puts a test player on it for a moment"]
    fn live_player_on_the_bus() {
        let id = "0123456789abcdef0123456789abcdef";
        let name = format!("{ROOT}.barebone.w{id}");
        let me = app(id);
        metadata_of(&me, "Song".into(), "Artist".into(), "".into(), Some(12.5), None).unwrap();
        actions_of(&me, vec!["play".into(), "pause".into(), "seekto".into()]).unwrap();
        state_of(&me, "playing", Some(3.0), 1.0).unwrap();
        let bus = zbus::blocking::Connection::session().unwrap();
        let props =
            zbus::blocking::Proxy::new(&bus, name.as_str(), PATH, "org.freedesktop.DBus.Properties").unwrap();
        let status: OwnedValue = props.call("Get", &(PLAYER, "PlaybackStatus")).unwrap();
        assert_eq!(String::try_from(status).unwrap(), "Playing");
        let position: OwnedValue = props.call("Get", &(PLAYER, "Position")).unwrap();
        assert!(i64::try_from(position).unwrap() >= 3_000_000);
        state_of(&me, "none", None, 1.0).unwrap();
        release(id);
        release(id);
        let owned: bool = bus
            .call_method(
                Some("org.freedesktop.DBus"),
                "/org/freedesktop/DBus",
                Some("org.freedesktop.DBus"),
                "NameHasOwner",
                &(name.as_str(),),
            )
            .unwrap()
            .body()
            .deserialize()
            .unwrap();
        assert!(!owned, "the name is gone after release");
    }

    fn shared(status: &'static str, base_us: i64, rate: f64) -> Shared {
        Shared { status, rate, base_us, since: Some(Instant::now()), ..Shared::default() }
    }

    #[test]
    fn paused_position_stays_and_playing_position_moves_at_the_rate() {
        assert_eq!(shared("Paused", 5_000_000, 2.0).position_us(), 5_000_000);
        assert_eq!(shared("Stopped", 0, 1.0).position_us(), 0);
        let moved = shared("Playing", 1_000_000, 2.0).position_us();
        assert!((1_000_000..1_100_000).contains(&moved), "{moved}");
    }

    #[test]
    fn artwork_must_be_a_known_image() {
        let dir = tempfile::tempdir().unwrap();
        env::set_var("XDG_RUNTIME_DIR", dir.path());
        let png = save_art("a1", b"\x89PNG\r\n\x1a\n0000").unwrap();
        assert_eq!(png.extension().and_then(|e| e.to_str()), Some("png"));
        assert!(save_art("a1", b"<svg>").is_none());
        assert!(save_art("a1", b"\x00\x00").is_none());
        remove_art(Some(png));
    }

    #[test]
    fn metadata_has_the_track_and_only_what_is_set() {
        let mut state = Shared::default();
        assert!(state.metadata().is_empty());
        state.meta = Some(Meta {
            track: "/org/mpris/MediaPlayer2/Track/3".into(),
            title: "Song".into(),
            artist: vec![],
            album: String::new(),
            length_us: Some(180_000_000),
            art_url: None,
        });
        let map = state.metadata();
        assert!(map.contains_key("mpris:trackid") && map.contains_key("xesam:title"));
        assert!(map.contains_key("mpris:length"));
        assert!(!map.contains_key("xesam:artist") && !map.contains_key("mpris:artUrl"));
    }
}
