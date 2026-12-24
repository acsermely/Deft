//! Native dialogs and the menu bar item. Dialog functions must run on the main thread. What both platforms share is
//! here: the wording of the questions, the menu of the tray item and the text a site controls. `mac` and `linux` hold
//! the dialogs themselves and the tray item.
use crate::{local, types::{App, Declared}};
use std::sync::Arc;
use tray_icon::menu::{Menu, MenuEvent, MenuItem, PredefinedMenuItem, Submenu};

#[cfg(target_os = "macos")]
mod mac;
#[cfg(target_os = "macos")]
pub use mac::{dialogs, AppMenu, Tray};

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
pub use linux::{dialogs, launch_token, raise, set_token, tray_shown, Panel, Tray};


/// Text a site controls (names, reasons, origins) becomes plain text here: control and bidi characters turn into
/// spaces, runs of spaces collapse, and anything longer than `max` characters is cut with "…" (max counts it).
pub fn clean(text: &str, max: usize) -> String {
    let spaced: String = text
        .chars()
        .map(|c| if c.is_control() || is_bidi(c) { ' ' } else { c })
        .collect();
    let collapsed = spaced.split_whitespace().collect::<Vec<_>>().join(" ");
    if collapsed.chars().count() <= max {
        return collapsed;
    }
    if max == 0 {
        return String::new();
    }
    let head: String = collapsed.chars().take(max - 1).collect();
    format!("{}…", head.trim_end())
}

fn is_bidi(c: char) -> bool {
    matches!(c, '\u{202A}'..='\u{202E}' | '\u{2066}'..='\u{2069}' | '\u{200E}' | '\u{200F}' | '\u{061C}')
}

/// The tray menu id for an action; the inverse of what `build_menu` puts in the ids.
pub fn action_for(id: &str) -> Option<TrayAction> {
    if let Some(app) = id.strip_prefix("open:") {
        return Some(TrayAction::Open(app.to_string()));
    }
    if let Some(app) = id.strip_prefix("export:") {
        return Some(TrayAction::Export(app.to_string()));
    }
    if let Some(app) = id.strip_prefix("uninstall:") {
        return Some(TrayAction::Uninstall(app.to_string()));
    }
    match id {
        "store" => Some(TrayAction::Store),
        "install" => Some(TrayAction::Install),
        "update" => Some(TrayAction::Update),
        "quit" => Some(TrayAction::Quit),
        "quit-app" => Some(TrayAction::QuitApp),
        _ => None,
    }
}

/// The title and text of the question for a capability an app asks for. `summary` says what, `reason` is the app's
/// own explanation.
pub fn grant_text(app: &App, summary: &str, reason: &str) -> (String, String) {
    let mut summary = clean(summary, 200);
    if let Some(first) = summary.chars().next() {
        summary = first.to_lowercase().collect::<String>() + &summary[first.len_utf8()..];
    }
    let title = format!("Allow “{}” to {}?", clean(&app.name, 80), summary);
    let text = format!(
        "{}\n\nThe app says: “{}”",
        clean(&app.origin, 200),
        clean(reason, 300)
    );
    (title, text)
}

/// The text of the install question: where the app comes from, and what it can use once installed.
pub fn install_text(app: &App) -> String {
    let mut text = clean(&app.origin, 200);
    text.push_str(&access_text(app));
    text
}

/// The text of the question for an app file: that it comes from a file that is not signed, then what it can use.
pub fn bundle_install_text(app: &App, file: &str) -> String {
    let mut text = format!(
        "It comes from the file “{}”. The file is not signed: install it only if you trust who sent it.",
        clean(file, 120)
    );
    text.push_str(&access_text(app));
    text
}

/// What the app can use once installed, as the install questions list it.
fn access_text(app: &App) -> String {
    let mut text = String::new();
    if app.capabilities.is_empty() {
        text.push_str("\n\nIt asks for no special access.");
    } else {
        text.push_str("\n\nOnce installed, it can use:");
        text.push_str(&listing(&app.capabilities));
        let all = app.capabilities.iter().any(|c| c.id == "files.all");
        if all {
            // Linux has no Library or Applications folder to leave out; the rest of home is the same.
            let left_out = if cfg!(target_os = "macos") {
                "except Library and hidden files at its top"
            } else {
                "except hidden files at its top"
            };
            text.push_str(&format!("\n\nFiles: everything in your home folder, {left_out}."));
        } else if app.capabilities.iter().any(|c| c.id.starts_with("files.")) {
            text.push_str("\n\nFiles: only in a folder you choose.");
        }
    }
    text
}

/// One line per capability: its id, then the app's reason for it.
pub fn listing(asked: &[Declared]) -> String {
    asked.iter().map(|d| format!("\n• {}: {}", clean(&d.id, 64), clean(&d.reason, 300))).collect()
}


#[derive(Clone, Debug, PartialEq)]
pub enum TrayAction { Open(String), Uninstall(String), Export(String), Store, Install, Update, QuitApp, Quit }

/// Where the choices of both menus go. `handler` runs on the main thread or a tray thread.
pub fn on_action(handler: impl Fn(TrayAction) + Send + Sync + 'static) {
    MenuEvent::set_event_handler(Some(Arc::new(move |event: MenuEvent| {
        if let Some(action) = action_for(event.id.as_ref()) {
            handler(action);
        }
    })));
}

/// `update`: the text of the update item and whether it can be chosen (macOS).
fn build_menu(apps: &[App], update: Option<(String, bool)>) -> Result<Menu, tray_icon::menu::Error> {
    let menu = Menu::new();
    menu.append(&MenuItem::with_id("store", "Store", true, None))?;
    menu.append(&PredefinedMenuItem::separator())?;
    for app in apps {
        menu.append(&MenuItem::with_id(format!("open:{}", app.id), clean(&app.name, 60), true, None))?;
    }
    if !apps.is_empty() {
        menu.append(&PredefinedMenuItem::separator())?;
    }
    menu.append(&MenuItem::with_id("install", "Install from address…", true, None))?;
    // Only the apps the Agent made have files to export; a website is its address.
    let made: Vec<&App> = apps.iter().filter(|app| local::slug_of(&app.origin).is_some()).collect();
    if !made.is_empty() {
        let export = Submenu::new("Export", true);
        for app in made {
            export.append(&MenuItem::with_id(format!("export:{}", app.id), format!("{}…", clean(&app.name, 60)), true, None))?;
        }
        menu.append(&export)?;
    }
    if !apps.is_empty() {
        let uninstall = Submenu::new("Uninstall", true);
        for app in apps {
            uninstall.append(&MenuItem::with_id(
                format!("uninstall:{}", app.id),
                clean(&app.name, 60),
                true,
                None,
            ))?;
        }
        menu.append(&PredefinedMenuItem::separator())?;
        menu.append(&uninstall)?;
    }
    menu.append(&PredefinedMenuItem::separator())?;
    if let Some((text, enabled)) = update {
        menu.append(&MenuItem::with_id("update", text, enabled, None))?;
    }
    menu.append(&MenuItem::with_id("quit", "Quit Barebone", true, None))?;
    Ok(menu)
}


/// The Barebone mark in one colour, as RGBA rows: 26 by 36 points. The dots of ic_launcher_foreground.xml, with the
/// send button's chevron cut out. Returns the pixels and their width and height.
pub fn mark_pixels(colour: [u8; 3]) -> (Vec<u8>, u32, u32) {
    const MARK: u32 = 26;
    const HEIGHT: u32 = 36;
    const TOP: u32 = (HEIGHT - MARK) / 2;
    /// Samples per pixel side, for smooth edges.
    const FINE: u32 = 8;
    // The mark spans 0.5..52.5 in its own units; its dots are bolder than in the app icon, to read at this size.
    let unit = 52.0 / (MARK * FINE) as f32;
    let mut rgba = Vec::with_capacity((MARK * HEIGHT * 4) as usize);
    for y in 0..HEIGHT {
        for x in 0..MARK {
            let mut hits = 0;
            for sub in 0..FINE * FINE {
                let px = 0.5 + ((x * FINE + sub % FINE) as f32 + 0.5) * unit;
                let py = 0.5 + ((y * FINE + sub / FINE) as f32 + 0.5 - (TOP * FINE) as f32) * unit;
                hits += in_mark(px, py) as u32;
            }
            rgba.extend_from_slice(&[colour[0], colour[1], colour[2], (hits * 255 / (FINE * FINE)) as u8]);
        }
    }
    (rgba, MARK, HEIGHT)
}

fn in_mark(x: f32, y: f32) -> bool {
    let near = |cx: f32, cy: f32, r: f32| (x - cx).hypot(y - cy) <= r;
    if near(42.0, 42.0, 10.0) {
        // The chevron: two diagonal strokes that meet at (44.45, 42).
        let along = ((44.45 - x + (y - 42.0).abs()) / 2.0).clamp(0.0, 4.55);
        let (dx, dy) = (x - (44.45 - along), (y - 42.0).abs() - along);
        return dx.hypot(dy) > 1.9;
    }
    // A gap keeps the bold dots off the button.
    !near(42.0, 42.0, 12.5) && [6.0, 24.0, 42.0].iter().any(|&cy| [6.0, 24.0, 42.0].iter().any(|&cx| (cx, cy) != (42.0, 42.0) && near(cx, cy, 5.3)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn clean_turns_controls_and_newlines_into_spaces() {
        assert_eq!(clean("Fake\nLine\r\n  here\tnow", 100), "Fake Line here now");
        assert_eq!(clean("a\u{0007}b\u{0000}c", 100), "a b c");
    }

    #[test]
    fn clean_removes_bidi_controls() {
        assert_eq!(clean("pay\u{202E}pal", 100), "pay pal");
        assert_eq!(clean("x\u{2066}y\u{2069}z\u{200E}\u{200F}", 100), "x y z");
    }

    #[test]
    fn clean_cuts_with_ellipsis_within_max() {
        assert_eq!(clean("abcdefghij", 5), "abcd…");
        assert_eq!(clean("abcde", 5), "abcde");
        assert_eq!(clean("abcdef", 1), "…");
        assert_eq!(clean("abcdef", 0), "");
        // Counts characters, not bytes.
        assert_eq!(clean("ééééé", 3), "éé…");
    }

    #[test]
    fn clean_keeps_a_cut_from_ending_in_a_space() {
        assert_eq!(clean("one two three", 5), "one…");
    }

    #[test]
    fn action_for_maps_ids() {
        assert_eq!(action_for("open:abc"), Some(TrayAction::Open("abc".into())));
        assert_eq!(action_for("uninstall:abc"), Some(TrayAction::Uninstall("abc".into())));
        assert_eq!(action_for("export:abc"), Some(TrayAction::Export("abc".into())));
        assert_eq!(action_for("install"), Some(TrayAction::Install));
        assert_eq!(action_for("quit"), Some(TrayAction::Quit));
        assert_eq!(action_for("quit-app"), Some(TrayAction::QuitApp));
        assert_eq!(action_for("nope"), None);
        assert_eq!(action_for("open"), None);
    }
}
