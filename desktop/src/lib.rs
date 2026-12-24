//! Barebone for the desktop: one service process, one system webview per app, and the bridge between them.
//! Everything except `host`, `ui` and the native modules is platform-neutral.
pub mod bridge;
pub mod bundle;
pub mod catalog;
pub mod cli;
pub mod events;
pub mod host;
pub mod launchers;
pub mod local;
pub mod logs;
pub mod modules;
pub mod registry;
pub mod store;
pub mod types;
pub mod ui;
#[cfg(target_os = "macos")]
pub mod update;

/// Where a web app's launcher enters the library (launcher/src/main.rs), on the main thread. Launchers stay the same
/// across updates, so neither the name nor the type may change.
#[cfg(target_os = "macos")]
#[no_mangle]
pub extern "C" fn barebone_main() -> i32 {
    cli::main()
}
