#!/usr/bin/env bash
# Makes the signed apt and pacman repositories from the packages in dist/, in dist/repo/linux/:
#   repo-linux.sh <fingerprint of the signing key>
# They hold one version, the newest. scripts/publish-desktop.sh uploads them; barebone.dev/linux/ serves them.
set -euo pipefail
export LC_ALL=C

key="${1:?the fingerprint of the signing key}"
here="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
version="$(sed -n 's/^version = "\(.*\)"$/\1/p' "$here/Cargo.toml" | head -1)"
deb="$here/dist/barebone_${version}_amd64.deb"
pkg="$here/dist/barebone-$version-1-x86_64.pkg.tar.zst"
for file in "$deb" "$pkg"; do
  [ -f "$file" ] || { echo "Missing $file: run package-linux.sh on Arch first" >&2; exit 1; }
done

out="$here/dist/repo/linux"
rm -rf "$here/dist/repo"
sign() { gpg --batch --yes --local-user "$key" --digest-algo SHA512 "$@"; }

# The public key, for the install script: the whole file, which has two keys while one replaces the other.
mkdir -p "$out"
gpg --batch --dearmor < "$here/packaging/linux/barebone-packages.asc" > "$out/barebone.gpg"

# apt: pool/ has the package, Packages describes it, Release has the hash of Packages and carries the signature.
apt="$out/apt"
index="main/binary-amd64"
mkdir -p "$apt/pool" "$apt/dists/stable/$index/by-hash/SHA256"
cp "$deb" "$apt/pool/"
{
  ar p "$deb" control.tar.gz | tar -xzO ./control
  echo "Filename: pool/$(basename "$deb")"
  echo "Size: $(stat -c %s "$deb")"
  echo "SHA256: $(sha256sum "$deb" | cut -d' ' -f1)"
} > "$apt/dists/stable/$index/Packages"
cd "$apt/dists/stable"
gzip -9nk "$index/Packages"
{
  echo "Origin: Barebone"
  echo "Label: Barebone"
  echo "Suite: stable"
  echo "Codename: stable"
  echo "Date: $(date -u '+%a, %d %b %Y %H:%M:%S UTC')"
  echo "Architectures: amd64"
  echo "Components: main"
  # apt then asks for the index by its hash, so an update during an upload never mixes two versions.
  echo "Acquire-By-Hash: yes"
  echo "SHA256:"
  for file in "$index/Packages" "$index/Packages.gz"; do
    hash="$(sha256sum "$file" | cut -d' ' -f1)"
    cp "$file" "$index/by-hash/SHA256/$hash"
    echo " $hash $(stat -c %s "$file") $file"
  done
} > Release
sign --clearsign -o InRelease Release
sign --armor --detach-sign -o Release.gpg Release

# pacman: the package and the database, each with a signature next to it.
arch="$out/arch/x86_64"
mkdir -p "$arch"
cp "$pkg" "$arch/"
cd "$arch"
sign --no-armor --detach-sign "$(basename "$pkg")"
repo-add --quiet --sign --key "$key" barebone.db.tar.gz "$(basename "$pkg")"
# repo-add makes links, and storage has none.
for name in barebone.db barebone.db.sig barebone.files barebone.files.sig; do
  cp --remove-destination "$(readlink -f "$name")" "$name"
done
rm -f barebone.*.tar.gz barebone.*.tar.gz.sig barebone.*.old*
echo "$out"
