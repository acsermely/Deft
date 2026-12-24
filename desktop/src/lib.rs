//! Barebone for the desktop: one service process, one system webview per app, and the bridge between them.
//! Everything except `host`, `ui` and the native modules is platform-neutral.
pub mod bridge;
pub mod bundle;
pub mod catalog;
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
