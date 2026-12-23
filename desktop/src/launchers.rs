//! The launchers of the web apps: one per installed app, so the desktop shows it as an app of its own and starts it in
//! its own process. macOS makes a Mac app in `~/Applications/Barebone` ([`mac`]); Linux writes a desktop entry for each
//! app ([`linux`]). Each launcher runs this program for its app.
#[cfg(target_os = "macos")]
mod mac;
#[cfg(target_os = "macos")]
pub use mac::*;

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
pub use linux::*;
