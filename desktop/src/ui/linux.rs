//! The Linux dialogs, the tray item and the Barebone window. Dialogs are GTK 3 windows whose text is plain (a site's
//! names and reasons never become markup). Each one answers the way that refuses by default, and closing it refuses.
use super::{bundle_install_text, clean, grant_text, install_text, listing, mark_pixels, build_menu, TrayAction};
use crate::{local, types::{App, Declared}};
use gtk::{gio, glib, prelude::*, FileChooserAction, ResponseType};
use std::{panic::AssertUnwindSafe, path::PathBuf, rc::Rc, sync::Mutex, time::{Duration, Instant}};
use tray_icon::{Icon, TrayIcon, TrayIconBuilder};

/// The mark's colour. Panels on Linux are mostly dark, so the mark is light, where macOS draws its template in black.
const MARK_COLOUR: [u8; 3] = [0xe6, 0xe6, 0xe6];

/// Text that keeps its line breaks: each line is cleaned on its own.
fn clean_lines(text: &str, max: usize) -> String {
    text.split('\n').map(|line| clean(line, max)).collect::<Vec<_>>().join("\n")
}

/// The right to come to the front that came with the last command, and when.
static TOKEN: Mutex<Option<(String, Instant)>> = Mutex::new(None);
/// How long it is used: fetching the app to install comes in between.
const TOKEN_LIFE: Duration = Duration::from_secs(20);

/// Keeps the token that came with a command for the next window that opens.
pub fn set_token(token: Option<String>) {
    if let Some(token) = token.filter(|t| t.len() <= 1024 && !t.contains('\0')) {
        *TOKEN.lock().unwrap_or_else(|e| e.into_inner()) = Some((token, Instant::now()));
    }
}

/// A token for a process that this one is about to start, made from the user's click here. None = the desktop has none,
/// or this is not the main thread.
pub fn launch_token() -> Option<String> {
    if !gtk::is_initialized_main_thread() {
        return None;
    }
    let context = gtk::gdk::Display::default()?.app_launch_context()?;
    // The desktop only reads the name and the flag; the process is started elsewhere. Without a time of ours GDK takes
    // that of the user's last input, which is the click.
    let flags = gio::AppInfoCreateFlags::SUPPORTS_STARTUP_NOTIFICATION;
    let info = gio::AppInfo::create_from_commandline("barebone", Some("Barebone"), flags).ok()?;
    context.startup_notify_id(Some(&info), &[]).map(|id| id.to_string())
}

/// Lets `window` come to the front with the token of the last command, if there is one.
pub fn raise(window: &impl IsA<gtk::Window>) {
    let token = TOKEN.lock().unwrap_or_else(|e| e.into_inner()).take();
    if let Some((token, _)) = token.filter(|(_, at)| at.elapsed() < TOKEN_LIFE) {
        window.set_startup_id(&token);
    }
}

pub mod dialogs {
    use super::*;

    /// The window a dialog belongs to, so that it opens over it: the app's own, or the Barebone window in use.
    fn parent() -> Option<gtk::Window> {
        let windows = gtk::Window::list_toplevels().into_iter().filter_map(|w| w.downcast::<gtk::Window>().ok());
        let shown: Vec<gtk::Window> = windows.filter(|w| w.is_visible() && w.window_type() == gtk::WindowType::Toplevel).collect();
        let active = shown.iter().find(|w| w.is_active()).cloned();
        active.or_else(|| crate::launchers::own_app().and_then(|_| shown.into_iter().next()))
    }

    /// Shows one question with plain text and returns the answer. Closing the window is `DeleteEvent`, which every
    /// caller reads as a refusal. The window is destroyed before returning.
    fn ask(title: &str, text: &str, buttons: &[(&str, ResponseType)], default: ResponseType) -> ResponseType {
        if !gtk::is_initialized_main_thread() {
            eprintln!("{title}: {text}");
            return ResponseType::DeleteEvent;
        }
        let dialog = gtk::Dialog::new();
        dialog.set_title(&clean(title, 200));
        dialog.set_modal(true);
        dialog.set_resizable(false);
        for (label, response) in buttons {
            dialog.add_button(label, *response);
        }
        dialog.set_default_response(default);
        let body = gtk::Label::new(Some(&clean_lines(text, 1000)));
        body.set_line_wrap(true);
        body.set_xalign(0.0);
        body.set_margin_start(16);
        body.set_margin_end(16);
        body.set_margin_top(16);
        body.set_margin_bottom(8);
        // The question again in the window itself: the desktop cuts a long title, and may show none.
        let heading = gtk::Label::new(Some(&clean(title, 400)));
        let bold = gtk::pango::AttrList::new();
        bold.insert(gtk::pango::AttrInt::new_weight(gtk::pango::Weight::Bold));
        heading.set_attributes(Some(&bold));
        heading.set_line_wrap(true);
        heading.set_max_width_chars(60);
        heading.set_xalign(0.0);
        heading.set_margin_start(16);
        heading.set_margin_end(16);
        heading.set_margin_top(16);
        body.set_max_width_chars(60);
        dialog.content_area().add(&heading);
        dialog.content_area().add(&body);
        dialog.set_transient_for(parent().as_ref());
        raise(&dialog);
        dialog.show_all();
        let answer = dialog.run();
        dialog.close();
        // SAFETY: the dialog is ours, and nothing uses it after this line.
        unsafe { dialog.destroy() };
        answer
    }

    /// Asks whether `app` may use a capability. True = allowed. Don't Allow is the default.
    pub fn grant(app: &App, _capability: &str, summary: &str, reason: &str) -> bool {
        let (title, text) = grant_text(app, summary, reason);
        ask(&title, &text, &[("Don't Allow", ResponseType::No), ("Allow", ResponseType::Yes)], ResponseType::No)
            == ResponseType::Yes
    }

    /// Asks whether to install `app`, listing what it declares. Cancel is the default.
    pub fn install(app: &App) -> bool {
        let title = format!("Install “{}”?", clean(&app.name, 80));
        let buttons = [("Cancel", ResponseType::Cancel), ("Install", ResponseType::Ok)];
        ask(&title, &install_text(app), &buttons, ResponseType::Cancel)
            == ResponseType::Ok
    }

    /// Asks whether to install `app` from the app file `file`. Cancel is the default.
    pub fn install_file(app: &App, file: &str) -> bool {
        let title = format!("Install “{}” from a file?", clean(&app.name, 80));
        let buttons = [("Cancel", ResponseType::Cancel), ("Install", ResponseType::Ok)];
        ask(&title, &bundle_install_text(app, file), &buttons, ResponseType::Cancel) == ResponseType::Ok
    }

    /// Asks to confirm one action that cannot be undone. Cancel is the default.
    pub fn confirm(app: &App, question: &str, action: &str) -> bool {
        let buttons = [("Cancel", ResponseType::Cancel), (action, ResponseType::Ok)];
        ask(&clean(&app.name, 80), &clean(question, 300), &buttons, ResponseType::Cancel)
            == ResponseType::Ok
    }

    /// One question for everything an installed app has not been allowed yet. Not Now is the default.
    pub fn allow_all(app: &App, asked: &[Declared]) -> bool {
        let title = format!("Allow “{}” to use these?", clean(&app.name, 80));
        let text = format!("{}\n{}", clean(&app.origin, 200), listing(asked));
        ask(&title, &text, &[("Not Now", ResponseType::No), ("Allow", ResponseType::Yes)], ResponseType::No)
            == ResponseType::Yes
    }

    /// A browser permission (`verb` reads as "use your camera"). Don't Allow is the default.
    pub fn permission(app: &App, verb: &str) -> bool {
        let title = format!("Allow “{}” to {}?", clean(&app.name, 80), verb);
        let text = format!("{}\n\nThe page asks for this while you use it.", clean(&app.origin, 200));
        ask(&title, &text, &[("Don't Allow", ResponseType::No), ("Allow", ResponseType::Yes)], ResponseType::No)
            == ResponseType::Yes
    }

    /// Asks for a web address; None = cancelled.
    pub fn address() -> Option<String> {
        if !gtk::is_initialized_main_thread() {
            return None;
        }
        let dialog = gtk::Dialog::new();
        dialog.set_title("Install from address");
        dialog.set_modal(true);
        dialog.add_button("Cancel", ResponseType::Cancel);
        dialog.add_button("Continue", ResponseType::Ok);
        dialog.set_default_response(ResponseType::Ok);
        let field = gtk::Entry::new();
        field.set_placeholder_text(Some("https://example.com"));
        field.set_activates_default(true);
        field.set_width_chars(40);
        let body = gtk::Label::new(Some("Enter the web address of the app."));
        body.set_xalign(0.0);
        body.set_margin_start(16);
        body.set_margin_end(16);
        body.set_margin_top(16);
        let area = dialog.content_area();
        area.add(&body);
        field.set_margin_start(16);
        field.set_margin_end(16);
        field.set_margin_top(8);
        field.set_margin_bottom(8);
        area.add(&field);
        dialog.set_transient_for(parent().as_ref());
        dialog.show_all();
        let pressed = dialog.run();
        let text = field.text().to_string();
        dialog.close();
        unsafe { dialog.destroy() };
        let text = text.trim();
        (pressed == ResponseType::Ok && !text.is_empty()).then(|| text.to_string())
    }

    /// The file chooser for `app`, with a title that says what the choice is for.
    fn chooser(title: &str, action: FileChooserAction, accept: &str) -> gtk::FileChooserNative {
        gtk::FileChooserNative::new(Some(title), parent().as_ref(), action, Some(accept), Some("Cancel"))
    }

    /// The path the user picked; None = cancelled.
    fn picked(chooser: &gtk::FileChooserNative) -> Option<PathBuf> {
        if chooser.run() != ResponseType::Accept {
            return None;
        }
        chooser.file().and_then(|file| file.path())
    }

    /// File picker for these extensions (without the dot); None = cancelled.
    pub fn pick_file(app: &App, extensions: &[&str]) -> Option<PathBuf> {
        if !gtk::is_initialized_main_thread() {
            return None;
        }
        let title = format!("Choose a file for “{}”.", clean(&app.name, 80));
        let chooser = chooser(&title, FileChooserAction::Open, "Choose");
        let filter = gtk::FileFilter::new();
        for extension in extensions {
            filter.add_pattern(&format!("*.{extension}"));
        }
        chooser.set_filter(&filter);
        picked(&chooser)
    }

    /// Folder picker; None = cancelled.
    pub fn pick_folder(app: &App) -> Option<PathBuf> {
        if !gtk::is_initialized_main_thread() {
            return None;
        }
        let chooser = chooser(
            &format!("“{}” will be able to read and change everything in the folder you choose.", clean(&app.name, 80)),
            FileChooserAction::SelectFolder,
            "Choose",
        );
        chooser.set_create_folders(true);
        picked(&chooser)
    }

    /// Save dialog with a suggested file name; None = cancelled.
    pub fn save_file(app: &App, name: &str) -> Option<PathBuf> {
        if !gtk::is_initialized_main_thread() {
            return None;
        }
        let title = format!("Choose where “{}” saves the file.", clean(&app.name, 80));
        let chooser = chooser(&title, FileChooserAction::Save, "Save");
        chooser.set_current_name(&clean(name, 255));
        chooser.set_create_folders(true);
        chooser.set_do_overwrite_confirmation(true);
        picked(&chooser)
    }

    /// Tells the user something went wrong. Also printed, so it is in the log.
    pub fn error(title: &str, message: &str) {
        eprintln!("{title}: {message}");
        if gtk::is_initialized_main_thread() {
            ask(&clean(title, 200), &clean_lines(message, 1000), &[("OK", ResponseType::Ok)], ResponseType::Ok);
        }
    }
}

/// The tray item. Where there is no tray (stock GNOME has none), the Barebone window does the same work.
pub struct Tray {
    icon: TrayIcon,
}

impl Tray {
    /// Main thread, after the event loop has started. libappindicator is loaded when the tray is built, and it panics
    /// when the library is missing: that is no tray, not a crash.
    pub fn new(apps: &[App]) -> Result<Self, String> {
        let built = std::panic::catch_unwind(AssertUnwindSafe(|| {
            let menu = build_menu(apps, None).map_err(|e| e.to_string())?;
            TrayIconBuilder::new()
                .with_icon(mark_icon()?)
                .with_tooltip("Barebone")
                .with_menu(Box::new(menu))
                .build()
                .map_err(|e| e.to_string())
        }));
        match built {
            Ok(Ok(icon)) => Ok(Self { icon }),
            Ok(Err(e)) => Err(e),
            Err(_) => Err("no tray: libayatana-appindicator is not installed".into()),
        }
    }

    pub fn set_apps(&self, apps: &[App]) {
        match build_menu(apps, None) {
            Ok(menu) => self.icon.set_menu(Some(Box::new(menu))),
            Err(e) => eprintln!("tray menu: {e}"),
        }
    }
}

/// Whether the desktop shows tray items now. Making one succeeds also where nobody shows it, as on stock GNOME.
pub fn tray_shown() -> bool {
    const WATCHER: &str = "org.kde.StatusNotifierWatcher";
    let shown = || -> zbus::Result<bool> {
        let bus = zbus::blocking::connection::Builder::session()?
            .method_timeout(std::time::Duration::from_secs(1))
            .build()?;
        zbus::blocking::Proxy::new(&bus, WATCHER, "/StatusNotifierWatcher", WATCHER)?
            .get_property("IsStatusNotifierHostRegistered")
    };
    shown().unwrap_or(false)
}

fn mark_icon() -> Result<Icon, String> {
    let (rgba, width, height) = mark_pixels(MARK_COLOUR);
    Icon::from_rgba(rgba, width, height).map_err(|e| e.to_string())
}

/// The Barebone window: the installed apps with Open and Uninstall, then Store, Install from address and Quit. Its
/// buttons send the same [`TrayAction`]s as the tray item. Closing it hides it and reports `on_close`.
pub struct Panel {
    window: gtk::Window,
    list: gtk::Box,
    action: Rc<dyn Fn(TrayAction)>,
}

impl Panel {
    /// Main thread, after GTK has started.
    pub fn new(apps: &[App], on_action: impl Fn(TrayAction) + 'static, on_close: impl Fn() + 'static) -> Self {
        let window = gtk::Window::new(gtk::WindowType::Toplevel);
        window.set_title("Barebone");
        window.set_default_size(420, 480);
        window.set_border_width(12);
        let action: Rc<dyn Fn(TrayAction)> = Rc::new(on_action);
        window.connect_delete_event(move |window, _| {
            window.hide();
            on_close();
            glib::Propagation::Stop
        });
        let outer = gtk::Box::new(gtk::Orientation::Vertical, 8);
        let list = gtk::Box::new(gtk::Orientation::Vertical, 6);
        let scroll = gtk::ScrolledWindow::new(None::<&gtk::Adjustment>, None::<&gtk::Adjustment>);
        scroll.set_policy(gtk::PolicyType::Never, gtk::PolicyType::Automatic);
        scroll.add(&list);
        outer.pack_start(&scroll, true, true, 0);
        let buttons = gtk::Box::new(gtk::Orientation::Horizontal, 6);
        for (label, action_for_button) in [
            ("Store", TrayAction::Store),
            ("Install from address…", TrayAction::Install),
            ("Quit", TrayAction::Quit),
        ] {
            let button = gtk::Button::with_label(label);
            let send = action.clone();
            button.connect_clicked(move |_| send(action_for_button.clone()));
            buttons.pack_start(&button, true, true, 0);
        }
        outer.pack_end(&buttons, false, false, 0);
        window.add(&outer);
        let panel = Self { window, list, action };
        panel.set_apps(apps);
        panel
    }

    /// Replaces the list of installed apps.
    pub fn set_apps(&self, apps: &[App]) {
        for child in self.list.children() {
            self.list.remove(&child);
        }
        if apps.is_empty() {
            let empty = gtk::Label::new(Some("No apps yet. Open the Store, or install one from its address."));
            self.list.pack_start(&empty, false, false, 0);
        }
        for app in apps {
            let row = gtk::Box::new(gtk::Orientation::Horizontal, 6);
            let name = gtk::Label::new(Some(&clean(&app.name, 60)));
            name.set_xalign(0.0);
            name.set_hexpand(true);
            row.pack_start(&name, true, true, 0);
            let open = gtk::Button::with_label("Open");
            let (send, id) = (self.action.clone(), app.id.clone());
            open.connect_clicked(move |_| send(TrayAction::Open(id.clone())));
            row.pack_start(&open, false, false, 0);
            // Only the apps the Agent made have files to export; a website is its address.
            if local::slug_of(&app.origin).is_some() {
                let export = gtk::Button::with_label("Export…");
                let (send, id) = (self.action.clone(), app.id.clone());
                export.connect_clicked(move |_| send(TrayAction::Export(id.clone())));
                row.pack_start(&export, false, false, 0);
            }
            let uninstall = gtk::Button::with_label("Uninstall");
            let (send, app) = (self.action.clone(), app.clone());
            uninstall.connect_clicked(move |_| {
                let question = "Uninstall this app? Its permissions and its own files go with it.";
                if dialogs::confirm(&app, question, "Uninstall") {
                    send(TrayAction::Uninstall(app.id.clone()));
                }
            });
            row.pack_start(&uninstall, false, false, 0);
            self.list.pack_start(&row, false, false, 0);
        }
        self.list.show_all();
    }

    pub fn show(&self) {
        raise(&self.window);
        self.window.show_all();
        self.window.present();
    }

    pub fn hide(&self) {
        self.window.hide();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use super::super::action_for;

    #[test]
    fn menu_ids_map_back_to_actions() {
        assert_eq!(action_for("open:abc"), Some(TrayAction::Open("abc".into())));
    }

    #[test]
    fn clean_lines_keeps_breaks_and_cleans_each_line() {
        assert_eq!(clean_lines("a\tb\nc\u{202E}d", 100), "a b\nc d");
    }
}
