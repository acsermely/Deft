//! Builds Barebone's public key into the launcher. scripts/bundle-mac.sh sets both variables: `BAREBONE_PUBLIC_KEY`
//! (base64 of 32 bytes), and `BAREBONE_DEV_KEY` for a throwaway key. Without a key (`cargo test`) no library passes.
fn main() {
    for (from, to) in [("BAREBONE_PUBLIC_KEY", "PUBLIC_KEY"), ("BAREBONE_DEV_KEY", "DEV_KEY")] {
        println!("cargo:rerun-if-env-changed={from}");
        println!("cargo:rustc-env={to}={}", std::env::var(from).unwrap_or_default());
    }
}
