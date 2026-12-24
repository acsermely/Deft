#!/usr/bin/env bash
# Builds Barebone for the system this runs on and uploads it to R2, where barebone.dev/download/ serves it: the Mac app on
# a Mac, the .deb and the Arch package on Linux. Installed Macs find the update in Barebone-mac.json. On Linux it also signs and uploads the apt and pacman repositories, which
# is how installed copies get updates; run it on Arch, with the signing key in gpg. web/README.md says how to set that up.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# The bucket the site reads downloads from (web/wrangler.toml); it also holds the APK.
BUCKET="deft-apk"

cd "$ROOT/web"
# Stops here when wrangler is logged in to another Cloudflare account.
bun "$ROOT/scripts/wrangler.ts" --check

upload() {
  echo "Uploading $(basename "$1") as $2"
  bun "$ROOT/scripts/wrangler.ts" r2 object put "$BUCKET/$2" --file "$1" --remote
}

dist="$ROOT/desktop/dist"
version="$(sed -n 's/^version = "\(.*\)"$/\1/p' "$ROOT/desktop/Cargo.toml" | head -1)"
case "$(uname -s)" in
  Darwin)
    # Installed copies update only to a higher version.
    live="$(mktemp)"
    trap 'rm -f "$live"' EXIT
    status="$(curl -sS -o "$live" -w '%{http_code}' https://barebone.dev/download/Barebone-mac.json)"
    case "$status" in
      200)
        published="$(sed -n 's/.*"version":"\([^"]*\)".*/\1/p' "$live")"
        if [ "$(printf '%s\n' "$published" "$version" | sort -V | tail -1)" = "$published" ]; then
          echo "Version $published is published: raise the version in desktop/Cargo.toml above it (now $version)" >&2
          exit 1
        fi
        ;;
      404) echo "First release for the Mac" ;;
      *) echo "Could not read the published version: Barebone-mac.json answered $status" >&2; exit 1 ;;
    esac

    "$ROOT/desktop/scripts/bundle-mac.sh"
    # ditto keeps the signature and the bundle's links, which zip can lose.
    ditto -c -k --keepParent "$dist/Barebone.app" "$dist/Barebone-mac.zip"
    bun "$ROOT/scripts/mac-signing.ts" update "$dist/Barebone-mac.zip" "$version" > "$dist/Barebone-mac.json"
    # The zip first, so the update never names a file that is not there yet.
    upload "$dist/Barebone-mac.zip" Barebone-mac.zip
    upload "$dist/Barebone-mac.json" Barebone-mac.json
    ;;
  Linux)
    # The site offers one build per package format, for x86_64.
    [ "$(uname -m)" = x86_64 ] || { echo "Run this on x86_64" >&2; exit 1; }
    for tool in gpg makepkg repo-add; do
      command -v "$tool" >/dev/null || { echo "Needs $tool: run this on Arch" >&2; exit 1; }
    done
    public="$ROOT/desktop/packaging/linux/barebone-packages.asc"
    [ -f "$public" ] || { echo "No signing key yet: see web/README.md" >&2; exit 1; }
    # During a change of keys the file has both; the first one signs.
    key="$(gpg --batch --show-keys --with-colons "$public" | awk -F: '/^fpr/ { print $10; exit }')"
    gpg --batch --list-secret-keys "$key" >/dev/null 2>&1 || { echo "The secret key $key is not in gpg here" >&2; exit 1; }

    # Installed copies update only to a higher version, and a package published once must not change.
    index="https://barebone.dev/linux/apt/dists/stable/main/binary-amd64/Packages"
    live="$(mktemp)"
    trap 'rm -f "$live"' EXIT
    status="$(curl -sS -o "$live" -w '%{http_code}' "$index")"
    case "$status" in
      200)
        published="$(sed -n 's/^Version: //p' "$live")"
        if [ "$(vercmp "$version" "$published")" -le 0 ]; then
          echo "Version $published is published: raise the version in desktop/Cargo.toml above it (now $version)" >&2
          exit 1
        fi
        ;;
      404) echo "First release of the Linux repositories" ;;
      *) echo "Could not read the published version: $index answered $status" >&2; exit 1 ;;
    esac

    "$ROOT/desktop/scripts/package-linux.sh"
    "$ROOT/desktop/scripts/repo-linux.sh" "$key"
    # Packages first and signed indexes last, so an index never names a file that is not there yet.
    repo="$dist/repo"
    (cd "$repo" && find linux -type f) | awk '
      { rank = 3 }
      /\.(deb|zst|zst\.sig)$|by-hash|barebone\.gpg$/ { rank = 1 }
      /Packages|\.files/ && !/by-hash/ { rank = 2 }
      { print rank, $0 }' | sort | cut -d' ' -f2 | while read -r file; do
      upload "$repo/$file" "$file" </dev/null
    done
    upload "$dist/barebone_${version}_amd64.deb" barebone.deb
    upload "$dist/barebone-$version-1-x86_64.pkg.tar.zst" barebone.pkg.tar.zst
    ;;
  *) echo "No desktop build for $(uname -s)" >&2; exit 1 ;;
esac
