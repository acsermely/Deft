//! The `barebone` program. Its code is in the library (`barebone::cli`), which the web apps' launchers on macOS call too.
fn main() -> std::process::ExitCode {
    std::process::ExitCode::from(barebone::cli::main() as u8)
}
