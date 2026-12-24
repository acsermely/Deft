//! The macOS dialogs, the menu bar item and the menus of an app window: AppKit alerts and panels, and the standard
//! shortcuts that macOS takes from the menu bar. Everything here is macOS only; `ui.rs` holds what both platforms share.
use super::*;
use std::path::PathBuf;
use tray_icon::menu::{accelerator::Accelerator, Menu, MenuItem, PredefinedMenuItem, Submenu};
use tray_icon::{Icon, TrayIcon, TrayIconBuilder};

pub mod dialogs {
    use super::*;
    use objc2::MainThreadMarker;
    use objc2_app_kit::{
        NSAlert, NSAlertFirstButtonReturn, NSAlertStyle, NSApplication, NSModalResponseOK, NSOpenPanel, NSSavePanel,
        NSTextField, NSView,
    };
    use objc2_foundation::{NSArray, NSPoint, NSRect, NSSize, NSString};

    /// Shows an alert and returns the index of the button pressed, or None if none was.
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
    fn activate(mtm: MainThreadMarker) {
        NSApplication::sharedApplication(mtm).activate();
    }

    fn main_thread() -> Option<MainThreadMarker> {
        MainThreadMarker::new()
    }

    fn path_of(url: Option<objc2::rc::Retained<objc2_foundation::NSURL>>) -> Option<PathBuf> {
        let path = url?.path()?;
        Some(PathBuf::from(path.to_string()))
    }

    pub fn grant(app: &App, _capability: &str, summary: &str, reason: &str) -> bool {
        let Some(mtm) = main_thread() else { return false };
        let (title, text) = grant_text(app, summary, reason);
        // Don't Allow is first, so it is the default and Return never grants.
        ask(mtm, NSAlertStyle::Informational, &title, &text, &["Don't Allow", "Allow"], None) == Some(1)
    }

    pub fn install(app: &App) -> bool {
        let Some(mtm) = main_thread() else { return false };
        let title = format!("Install “{}”?", clean(&app.name, 80));
        let text = install_text(app);
        ask(mtm, NSAlertStyle::Informational, &title, &text, &["Install", "Cancel"], None) == Some(0)
    }

    /// Asks whether to install `app` from the app file `file`. Cancel is the default.
    pub fn install_file(app: &App, file: &str) -> bool {
        let Some(mtm) = main_thread() else { return false };
        let title = format!("Install “{}” from a file?", clean(&app.name, 80));
        let text = bundle_install_text(app, file);
        ask(mtm, NSAlertStyle::Informational, &title, &text, &["Install", "Cancel"], None) == Some(0)
    }

    pub fn confirm(app: &App, question: &str, action: &str) -> bool {
        let Some(mtm) = main_thread() else { return false };
        let title = clean(&app.name, 80);
        ask(mtm, NSAlertStyle::Warning, &title, &clean(question, 300), &["Cancel", action], None) == Some(1)
    }

    /// One question for everything an installed app has not been allowed yet.
    pub fn allow_all(app: &App, asked: &[Declared]) -> bool {
        let Some(mtm) = main_thread() else { return false };
        let title = format!("Allow “{}” to use these?", clean(&app.name, 80));
        let text = format!("{}\n{}", clean(&app.origin, 200), listing(asked));
        ask(mtm, NSAlertStyle::Informational, &title, &text, &["Allow", "Not Now"], None) == Some(0)
    }

    /// Asks for a web address; None = cancelled.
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

    /// Says that there is an update. True: install it now.
    pub fn update(version: &str) -> bool {
        let Some(mtm) = main_thread() else { return false };
        let title = format!("Barebone {} is available", clean(version, 40));
        let text = "You have version ".to_string() + env!("CARGO_PKG_VERSION")
            + ". Barebone starts again after the update. Open web apps go on, and use the new version the next time you open them.";
        ask(mtm, NSAlertStyle::Informational, &title, &text, &["Update and Restart", "Later"], None) == Some(0)
    }

    pub fn up_to_date() {
        let Some(mtm) = main_thread() else { return };
        let text = format!("Version {} is the newest.", env!("CARGO_PKG_VERSION"));
        ask(mtm, NSAlertStyle::Informational, "Barebone is up to date", &text, &["OK"], None);
    }

    pub fn error(title: &str, message: &str) {
        let Some(mtm) = main_thread() else {
            eprintln!("{title}: {message}");
            return;
        };
        ask(mtm, NSAlertStyle::Warning, &clean(title, 200), &clean(message, 1000), &["OK"], None);
    }
}

/// The menu bar item: "Store", installed apps (open, export, uninstall), "Install from address…", updates, "Quit".
pub struct Tray {
    icon: TrayIcon,
}

impl Tray {
    /// Main thread, after the event loop has started.
    pub fn new(apps: &[App], update: Option<(String, bool)>) -> Result<Self, String> {
        let menu = build_menu(apps, update).map_err(|e| e.to_string())?;
        let icon = TrayIconBuilder::new()
            .with_icon_templated(mark_icon()?)
            .with_tooltip("Barebone")
            .with_menu(Box::new(menu))
            .build()
            .map_err(|e| e.to_string())?;
        Ok(Self { icon })
    }

    pub fn set_apps(&self, apps: &[App], update: Option<(String, bool)>) {
        match build_menu(apps, update) {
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

/// The Barebone mark as a template (black, alpha only), so macOS draws it in the menu bar's colour: the dots of
/// ic_launcher_foreground.xml, with the send button's chevron cut out. macOS makes the 36 rows 18 points high; the mark
/// takes 26 of them, as tall as the system's own icons.
fn mark_icon() -> Result<Icon, String> {
    let (rgba, width, height) = mark_pixels([0, 0, 0]);
    Icon::from_rgba(rgba, width, height).map_err(|e| e.to_string())
}
