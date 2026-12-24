//! What the launcher and Barebone.app must agree on: which library is ours. Part of the launcher, so the rule in main.rs
//! holds here too: a change needs a higher `LAUNCHER`, and macOS then asks for every permission again.
use ed25519_dalek::{Signature, VerifyingKey};

/// The public half of the key this build was signed with (base64), from scripts/bundle-mac.sh. Empty in other builds.
pub const PUBLIC_KEY: &str = env!("PUBLIC_KEY");
/// Built with `--dev-key`: the launcher then takes `BAREBONE_*` settings from its environment.
pub const DEV: bool = !env!("DEV_KEY").is_empty();

/// Whether `signature` is the signature of `library` by the key `public_key`.
pub fn is_signed(library: &[u8], signature: &[u8], public_key: &str) -> bool {
    let check = || {
        let key = VerifyingKey::from_bytes(&base64(public_key)?.try_into().ok()?).ok()?;
        key.verify_strict(library, &Signature::from_slice(signature).ok()?).ok()
    };
    check().is_some()
}

fn base64(text: &str) -> Option<Vec<u8>> {
    const ALPHABET: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let (mut out, mut bits, mut count) = (Vec::new(), 0u32, 0);
    for c in text.trim_end_matches('=').bytes() {
        bits = bits << 6 | ALPHABET.iter().position(|a| *a == c)? as u32;
        count += 6;
        if count >= 8 {
            count -= 8;
            out.push((bits >> count) as u8);
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use ed25519_dalek::{Signer, SigningKey};

    #[test]
    fn only_our_key_and_the_same_bytes_pass() {
        // The public key of the secret [1; 32], as `mac-signing.ts public` prints it.
        const OURS: &str = "iojj3XQJ8ZX9UtstPLpdcspnCb8dlBIb83SIAbQPb1w=";
        let sign = |secret: u8| SigningKey::from_bytes(&[secret; 32]).sign(b"code").to_bytes();
        assert!(is_signed(b"code", &sign(1), OURS));
        assert!(!is_signed(b"c0de", &sign(1), OURS), "changed after signing");
        assert!(!is_signed(b"code", &sign(2), OURS), "another key");
        assert!(!is_signed(b"code", b"", OURS), "no signature");
        assert!(!is_signed(b"code", &sign(1), ""), "built without a key");
        assert!(!is_signed(b"code", &sign(1), "not base64!"));
    }
}
