//! Native dialogs and the menu bar item. Dialog functions must run on the main thread.
use crate::types::{App, Declared};
use std::path::PathBuf;
use std::sync::Arc;
use tray_icon::menu::{accelerator::Accelerator, Menu, MenuEvent, MenuItem, PredefinedMenuItem, Submenu};
use tray_icon::{Icon, TrayIcon, TrayIconBuilder};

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
    if let Some(app) = id.strip_prefix("uninstall:") {
        return Some(TrayAction::Uninstall(app.to_string()));
    }
    match id {
        "store" => Some(TrayAction::Store),
        "install" => Some(TrayAction::Install),
        "quit" => Some(TrayAction::Quit),
        "quit-app" => Some(TrayAction::QuitApp),
        _ => None,
    }
}

pub mod dialogs {
    use super::*;
    #[cfg(target_os = "macos")]
    use objc2::MainThreadMarker;
    #[cfg(target_os = "macos")]
    use objc2_app_kit::{
        NSAlert, NSAlertFirstButtonReturn, NSAlertStyle, NSApplication, NSModalResponseOK, NSOpenPanel, NSSavePanel,
        NSTextField, NSView,
    };
    #[cfg(target_os = "macos")]
    use objc2_foundation::{NSArray, NSPoint, NSRect, NSSize, NSString};

    /// Shows an alert and returns the index of the button pressed, or None if none was.
    #[cfg(target_os = "macos")]
    fn ask(
        mtm: MainThreadMarker,
        style: NSAlertStyle,
        title: &str,
        text: &str,
        buttons: &[&str],
        accessory: Option<&NSView>,
    ) -> Option<usize> {
        let alert = NSAlert::new(mtm);
        alert.setAlertStyle(style);
        alert.setMessageText(&NSString::from_str(title));
        alert.setInformativeText(&NSString::from_str(text));
        for button in buttons {
            alert.addButtonWithTitle(&NSString::from_str(button));
        }
        if let Some(view) = accessory {
            alert.setAccessoryView(Some(view));
            alert.window().setInitialFirstResponder(Some(view));
        }
        activate(mtm);
        let index = alert.runModal() - NSAlertFirstButtonReturn;
        usize::try_from(index).ok().filter(|&i| i < buttons.len())
    }

    /// Brings Barebone to the front so its dialog is not hidden behind other apps.
    #[cfg(target_os = "macos")]
    fn activate(mtm: MainThreadMarker) {
        NSApplication::sharedApplication(mtm).activate();
    }

    #[cfg(target_os = "macos")]
    fn main_thread() -> Option<MainThreadMarker> {
        MainThreadMarker::new()
    }

    #[cfg(target_os = "macos")]
    fn path_of(url: Option<objc2::rc::Retained<objc2_foundation::NSURL>>) -> Option<PathBuf> {
        let path = url?.path()?;
        Some(PathBuf::from(path.to_string()))
    }

    #[cfg(target_os = "macos")]
    pub fn grant(app: &App, _capability: &str, summary: &str, reason: &str) -> bool {
        let Some(mtm) = main_thread() else { return false };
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
        // Don't Allow is first, so it is the default and Return never grants.
        ask(mtm, NSAlertStyle::Informational, &title, &text, &["Don't Allow", "Allow"], None) == Some(1)
    }

    #[cfg(not(target_os = "macos"))]
    pub fn grant(_app: &App, _capability: &str, _summary: &str, _reason: &str) -> bool {
        false
    }

    #[cfg(target_os = "macos")]
    pub fn install(app: &App) -> bool {
        let Some(mtm) = main_thread() else { return false };
        let title = format!("Install “{}”?", clean(&app.name, 80));
        let mut text = clean(&app.origin, 200);
        if app.capabilities.is_empty() {
            text.push_str("\n\nIt asks for no special access.");
        } else {
            text.push_str("\n\nOnce installed, it can use:");
            text.push_str(&listing(&app.capabilities));
            let all = app.capabilities.iter().any(|c| c.id == "files.all");
            if all {
                text.push_str("\n\nFiles: everything in your home folder, except Library and hidden files at its top.");
            } else if app.capabilities.iter().any(|c| c.id.starts_with("files.")) {
                text.push_str("\n\nFiles: only in a folder you choose.");
            }
        }
        ask(mtm, NSAlertStyle::Informational, &title, &text, &["Install", "Cancel"], None) == Some(0)
    }

    #[cfg(target_os = "macos")]
    pub fn confirm(app: &App, question: &str, action: &str) -> bool {
        let Some(mtm) = main_thread() else { return false };
        let title = clean(&app.name, 80);
        ask(mtm, NSAlertStyle::Warning, &title, &clean(question, 300), &["Cancel", action], None) == Some(1)
    }

    #[cfg(not(target_os = "macos"))]
    pub fn confirm(_app: &App, _question: &str, _action: &str) -> bool {
        false
    }

    /// One question for everything an installed app has not been allowed yet.
    #[cfg(target_os = "macos")]
    pub fn allow_all(app: &App, asked: &[Declared]) -> bool {
        let Some(mtm) = main_thread() else { return false };
        let title = format!("Allow “{}” to use these?", clean(&app.name, 80));
        let text = format!("{}\n{}", clean(&app.origin, 200), listing(asked));
        ask(mtm, NSAlertStyle::Informational, &title, &text, &["Allow", "Not Now"], None) == Some(0)
    }

    #[cfg(not(target_os = "macos"))]
    pub fn allow_all(_app: &App, _asked: &[Declared]) -> bool {
        false
    }

    #[cfg(target_os = "macos")]
    fn listing(asked: &[Declared]) -> String {
        asked.iter().map(|d| format!("\n• {}: {}", clean(&d.id, 64), clean(&d.reason, 300))).collect()
    }

    #[cfg(not(target_os = "macos"))]
    pub fn install(_app: &App) -> bool {
        false
    }

    /// Asks for a web address; None = cancelled.
    #[cfg(target_os = "macos")]
    pub fn address() -> Option<String> {
        let mtm = main_thread()?;
        let field = NSTextField::new(mtm);
        field.setFrame(NSRect::new(NSPoint::new(0.0, 0.0), NSSize::new(320.0, 24.0)));
        field.setPlaceholderString(Some(&NSString::from_str("https://example.com")));
        let accessory: &NSView = &field;
        let pressed = ask(
            mtm,
            NSAlertStyle::Informational,
            "Install from address",
            "Enter the web address of the app.",
            &["Continue", "Cancel"],
            Some(accessory),
        );
        let text = field.stringValue().to_string();
        let text = text.trim();
        (pressed == Some(0) && !text.is_empty()).then(|| text.to_string())
    }

    #[cfg(not(target_os = "macos"))]
    pub fn address() -> Option<String> {
        None
    }

    #[cfg(target_os = "macos")]
    pub fn pick_file(app: &App, extensions: &[&str]) -> Option<PathBuf> {
        let mtm = main_thread()?;
        let panel = NSOpenPanel::openPanel(mtm);
        let types: Vec<_> = extensions.iter().map(|e| NSString::from_str(e)).collect();
        // The replacement needs another framework for the same list.
        #[allow(deprecated)]
        panel.setAllowedFileTypes(Some(&NSArray::from_retained_slice(&types)));
        panel.setMessage(Some(&NSString::from_str(&format!("Choose a file for “{}”.", clean(&app.name, 80)))));
        activate(mtm);
        if panel.runModal() != NSModalResponseOK {
            return None;
        }
        path_of(panel.URL())
    }

    #[cfg(target_os = "macos")]
    pub fn pick_folder(app: &App) -> Option<PathBuf> {
        let mtm = main_thread()?;
        let panel = NSOpenPanel::openPanel(mtm);
        panel.setCanChooseFiles(false);
        panel.setCanChooseDirectories(true);
        panel.setAllowsMultipleSelection(false);
        panel.setCanCreateDirectories(true);
        panel.setMessage(Some(&NSString::from_str(&format!(
            "“{}” will be able to read and change everything in the folder you choose.",
            clean(&app.name, 80)
        ))));
        activate(mtm);
        if panel.runModal() != NSModalResponseOK {
            return None;
        }
        path_of(panel.URL())
    }

    #[cfg(not(target_os = "macos"))]
    pub fn pick_file(_app: &App, _extensions: &[&str]) -> Option<PathBuf> {
        None
    }
    #[cfg(not(target_os = "macos"))]
    pub fn pick_folder(_app: &App) -> Option<PathBuf> {
        None
    }

    #[cfg(target_os = "macos")]
    pub fn save_file(app: &App, name: &str) -> Option<PathBuf> {
        let mtm = main_thread()?;
        let panel = NSSavePanel::savePanel(mtm);
        panel.setNameFieldStringValue(&NSString::from_str(&clean(name, 255)));
        panel.setCanCreateDirectories(true);
        panel.setMessage(Some(&NSString::from_str(&format!(
            "Choose where “{}” saves the file.",
            clean(&app.name, 80)
        ))));
        activate(mtm);
        if panel.runModal() != NSModalResponseOK {
            return None;
        }
        path_of(panel.URL())
    }

    #[cfg(not(target_os = "macos"))]
    pub fn save_file(_app: &App, _name: &str) -> Option<PathBuf> {
        None
    }

    #[cfg(target_os = "macos")]
    pub fn error(title: &str, message: &str) {
        let Some(mtm) = main_thread() else {
            eprintln!("{title}: {message}");
            return;
        };
        ask(mtm, NSAlertStyle::Warning, &clean(title, 200), &clean(message, 1000), &["OK"], None);
    }

    #[cfg(not(target_os = "macos"))]
    pub fn error(title: &str, message: &str) {
        eprintln!("{title}: {message}");
    }
}

#[derive(Clone, Debug, PartialEq)]
pub enum TrayAction { Open(String), Uninstall(String), Store, Install, QuitApp, Quit }

/// Where the choices of both menus go. `handler` runs on the main thread or a tray thread.
pub fn on_action(handler: impl Fn(TrayAction) + Send + Sync + 'static) {
    MenuEvent::set_event_handler(Some(Arc::new(move |event: MenuEvent| {
        if let Some(action) = action_for(event.id.as_ref()) {
            handler(action);
        }
    })));
}

/// The menu bar item: "Store", installed apps (open, uninstall), "Install from address…", "Quit".
pub struct Tray {
    icon: TrayIcon,
}

impl Tray {
    /// Main thread, after the event loop has started.
    pub fn new(apps: &[App]) -> Result<Self, String> {
        let menu = build_menu(apps).map_err(|e| e.to_string())?;
        let icon = TrayIconBuilder::new()
            .with_icon_templated(mark_icon()?)
            .with_tooltip("Barebone")
            .with_menu(Box::new(menu))
            .build()
            .map_err(|e| e.to_string())?;
        Ok(Self { icon })
    }

    pub fn set_apps(&self, apps: &[App]) {
        match build_menu(apps) {
            Ok(menu) => self.icon.set_menu(Some(Box::new(menu))),
            Err(e) => eprintln!("tray menu: {e}"),
        }
    }
}

/// The menus at the top of the screen while an app window is in front. macOS takes the standard shortcuts from here, so
/// without it Cmd+Q, Cmd+W and even Cmd+C and Cmd+V in a page do nothing. Quit is our own item and not the predefined
/// one, so the page's session is closed first. [`on_action`] sets the handler for this menu and the tray's.
pub struct AppMenu {
    /// Keeps the menus alive.
    _menu: Menu,
    quit: MenuItem,
}

impl AppMenu {
    pub fn new() -> Result<AppMenu, String> {
        build_app_menu().map_err(|e| e.to_string())
    }

    pub fn set_app(&self, name: &str) {
        self.quit.set_text(format!("Quit {}", clean(name, 60)));
    }
}

fn build_app_menu() -> Result<AppMenu, tray_icon::menu::Error> {
    let shortcut: Accelerator = "Cmd+Q".parse().expect("a valid shortcut");
    let quit = MenuItem::with_id("quit-app", "Quit App", true, Some(shortcut));
    let barebone = Submenu::with_items("Barebone", true, &[
        &PredefinedMenuItem::hide(None),
        &PredefinedMenuItem::hide_others(None),
        &PredefinedMenuItem::show_all(None),
        &PredefinedMenuItem::separator(),
        &quit,
    ])?;
    let edit = Submenu::with_items("Edit", true, &[
        &PredefinedMenuItem::undo(None),
        &PredefinedMenuItem::redo(None),
        &PredefinedMenuItem::separator(),
        &PredefinedMenuItem::cut(None),
        &PredefinedMenuItem::copy(None),
        &PredefinedMenuItem::paste(None),
        &PredefinedMenuItem::select_all(None),
    ])?;
    let window = Submenu::with_items("Window", true, &[
        &PredefinedMenuItem::minimize(None),
        &PredefinedMenuItem::fullscreen(None),
        &PredefinedMenuItem::separator(),
        &PredefinedMenuItem::close_window(None),
    ])?;
    let menu = Menu::with_items(&[&barebone, &edit, &window])?;
    menu.init_for_nsapp();
    window.set_as_windows_menu_for_nsapp();
    Ok(AppMenu { _menu: menu, quit })
}

fn build_menu(apps: &[App]) -> Result<Menu, tray_icon::menu::Error> {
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
    menu.append(&MenuItem::with_id("quit", "Quit Barebone", true, None))?;
    Ok(menu)
}

/// The Barebone mark as a template (black, alpha only), so macOS draws it in the menu bar's colour: the dots of
/// ic_launcher_foreground.xml, with the send button's chevron cut out. macOS makes the 36 rows 18 points high; the mark
/// takes 26 of them, as tall as the system's own icons.
fn mark_icon() -> Result<Icon, String> {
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
            rgba.extend_from_slice(&[0, 0, 0, (hits * 255 / (FINE * FINE)) as u8]);
        }
    }
    Icon::from_rgba(rgba, MARK, HEIGHT).map_err(|e| e.to_string())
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
        assert_eq!(action_for("install"), Some(TrayAction::Install));
        assert_eq!(action_for("quit"), Some(TrayAction::Quit));
        assert_eq!(action_for("quit-app"), Some(TrayAction::QuitApp));
        assert_eq!(action_for("nope"), None);
        assert_eq!(action_for("open"), None);
    }
}
