//! Builds Barebone's public key into the launcher: `BAREBONE_PUBLIC_KEY` (base64 of 32 bytes), which
//! scripts/bundle-mac.sh sets. Without it (`cargo test`) the launcher refuses every library.
fn main() {
    println!("cargo:rerun-if-env-changed=BAREBONE_PUBLIC_KEY");
    println!("cargo:rustc-env=PUBLIC_KEY={}", std::env::var("BAREBONE_PUBLIC_KEY").unwrap_or_default());
}
