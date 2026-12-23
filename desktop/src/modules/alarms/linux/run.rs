//! `barebone alarms`, started by the systemd timer: shows each due alarm as a notification, marks it fired and sets the
//! timer for the next one. Then it waits for clicks on what it showed, for 30 minutes at most, and exits when none is
//! left. A new alarm that comes due meanwhile is shown by the same process, since a timer start would do nothing while
//! this one runs.
use super::{edit, init, installed, now_ms, read, sync, timer, Alarm};
use crate::{launchers, modules::notifications, types::BridgeError};
use std::{
    collections::HashMap,
    path::{Path, PathBuf},
    sync::mpsc::{self, RecvTimeoutError},
    thread,
    time::{Duration, Instant},
};
use zbus::blocking::{fdo::DBusProxy, Connection, Proxy};
use zbus::names::BusName;

const SERVICE: &str = "org.freedesktop.Notifications";
const PATH: &str = "/org/freedesktop/Notifications";
/// How long a process waits for clicks on the notifications it showed.
const WAIT: Duration = Duration::from_secs(30 * 60);
/// How long the desktop gets to start its notification service.
const DESKTOP: Duration = Duration::from_secs(5 * 60);

/// What the notification service told us about a notification.
enum Heard {
    Closed(u32),
    Invoked(u32, String),
}

/// Runs one round of due alarms, then waits for clicks as described above.
pub fn process(dir: PathBuf) -> Result<(), String> {
    init(&dir);
    let units = match timer::Units::for_process() {
        Ok(units) => Some(units),
        Err(e) => {
            eprintln!("alarms: {}", e.message);
            None
        }
    };
    let (tx, rx) = mpsc::channel();
    match notifications::session_bus() {
        Ok(bus) => {
            wait_for_desktop(&bus);
            thread::spawn(move || listen(bus, tx));
        }
        Err(e) => eprintln!("alarms: {}", e.message),
    }
    let deadline = Instant::now() + WAIT;
    // The notifications on screen: the server's number to the app and the alarm.
    let mut shown: HashMap<u32, (String, String)> = HashMap::new();
    loop {
        let now = now_ms();
        for alarm in read(&dir)?.into_iter().filter(|a| !a.fired && a.at <= now) {
            if let Some(server) = ring(&dir, &alarm)? {
                shown.insert(server, (alarm.app.clone(), alarm.id.clone()));
            }
        }
        // The timer follows the file, set under the timer lock (see `sync`); the same time paces the wait below.
        let next = match &units {
            Some(units) => match sync(&dir, units) {
                Ok(next) => next,
                Err(e) => {
                    eprintln!("alarms: {}", e.message);
                    read(&dir)?.iter().filter(|a| !a.fired).map(|a| a.at).min()
                }
            },
            None => read(&dir)?.iter().filter(|a| !a.fired).map(|a| a.at).min(),
        };
        if shown.is_empty() {
            // Only an alarm that came due while the timer was set again is left to do.
            if next.is_some_and(|at| at <= now_ms()) {
                continue;
            }
            return Ok(());
        }
        let mut wait = deadline.saturating_duration_since(Instant::now());
        if let Some(at) = next {
            wait = wait.min(Duration::from_millis((at - now_ms()).max(0) as u64));
        }
        match rx.recv_timeout(wait) {
            Ok(Heard::Closed(server)) => {
                shown.remove(&server);
            }
            Ok(Heard::Invoked(server, key)) => {
                if let Some((app, id)) = shown.remove(&server) {
                    // A click on the notification itself (or its Open button) opens the app.
                    if key == "default" || key == "open" {
                        click(&dir, &app, &id);
                    }
                }
            }
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => return Ok(()),
        }
        if Instant::now() >= deadline {
            return Ok(());
        }
    }
}

/// Alarms missed while the computer was off are due as soon as the user logs in, which is before the desktop can show
/// them. Waits for the notification service, at most `DESKTOP`.
fn wait_for_desktop(bus: &Connection) {
    let Ok(dbus) = DBusProxy::new(bus) else { return };
    let start = Instant::now();
    while start.elapsed() < DESKTOP {
        let running = BusName::from_static_str(SERVICE).ok().and_then(|name| dbus.name_has_owner(name).ok());
        let startable = || dbus.list_activatable_names().is_ok_and(|all| all.iter().any(|name| name.as_str() == SERVICE));
        // One that starts on demand still needs a screen to draw on.
        let screen = std::env::var_os("WAYLAND_DISPLAY").or_else(|| std::env::var_os("DISPLAY")).is_some();
        if running == Some(true) || (screen && startable()) {
            return;
        }
        thread::sleep(Duration::from_secs(1));
    }
}

/// Shows one due alarm and marks it fired, under the lock, so a cancel just before is respected. An alarm of an app
/// that is not installed is dropped without a notification. Returns the server's number of what it showed.
fn ring(dir: &Path, alarm: &Alarm) -> Result<Option<u32>, String> {
    let Some(app) = installed(dir, &alarm.app) else {
        edit(dir, |alarms| alarms.retain(|a| a.id != alarm.id))?;
        return Ok(None);
    };
    let claimed = edit(dir, |alarms| {
        let slot = alarms.iter_mut().find(|a| a.id == alarm.id && !a.fired)?;
        slot.fired = true;
        Some(slot.clone())
    })?;
    let Some(claimed) = claimed else { return Ok(None) };
    match notifications::show_alarm(&app.id, &app.name, &claimed.id, &claimed.title, &claimed.body) {
        Ok(server) => Ok(Some(server)),
        // It stays fired without a notification: the page hears about it when the app opens.
        Err(BridgeError { message, .. }) => {
            eprintln!("alarms: {message}");
            Ok(None)
        }
    }
}

/// A click on an alarm's notification: the app opens, and goes to the alarm's address when it has one.
fn click(dir: &Path, app: &str, id: &str) {
    let marked = edit(dir, |alarms| {
        alarms.iter_mut().find(|a| a.id == id && a.app == app).map(|a| {
            a.open = a.url.is_some();
        })
    });
    if !matches!(marked, Ok(Some(()))) {
        return;
    }
    if let Err(e) = launchers::open_other(app) {
        eprintln!("alarms: {e}");
    }
}

/// Reads the notification service's signals onto the channel. Only the service's current owner counts.
fn listen(bus: Connection, tx: mpsc::Sender<Heard>) {
    let Ok(proxy) = Proxy::new(&bus, SERVICE, PATH, SERVICE) else { return };
    let Ok(signals) = proxy.receive_all_signals() else { return };
    for message in signals {
        let header = message.header();
        if !from_service(&bus, header.sender()) {
            continue;
        }
        let heard = match header.member().map(|m| m.as_str()) {
            Some("ActionInvoked") => {
                message.body().deserialize::<(u32, String)>().ok().map(|(s, k)| Heard::Invoked(s, k))
            }
            Some("NotificationClosed") => {
                message.body().deserialize::<(u32, u32)>().ok().map(|(s, _)| Heard::Closed(s))
            }
            _ => None,
        };
        if let Some(heard) = heard {
            if tx.send(heard).is_err() {
                return;
            }
        }
    }
}

/// Whether a signal came from the service's current owner of its name.
fn from_service(bus: &Connection, sender: Option<&zbus::names::UniqueName<'_>>) -> bool {
    let Some(sender) = sender else { return false };
    let owner = DBusProxy::new(bus)
        .ok()
        .and_then(|dbus| dbus.get_name_owner(BusName::from_static_str(SERVICE).ok()?).ok());
    owner.is_some_and(|owner| owner.as_str() == sender.as_str())
}
