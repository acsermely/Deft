#!/usr/bin/env bash
# Makes the Linux packages in dist/: a .deb always, and an Arch package where makepkg is installed.
# Needs only ar and tar for the .deb, so it also runs on Arch. The program runs on systems whose C library is at least
# as new as the one it needs; more than MAX_GLIBC (Ubuntu 24.04) is refused, then build on an older system.
set -euo pipefail
MAX_GLIBC=2.39

here="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$here"
command -v cargo >/dev/null 2>&1 || export PATH="$HOME/.cargo/bin:$PATH"

cargo build --release --locked
target="${CARGO_TARGET_DIR:-$here/target}"
version="$(sed -n 's/^version = "\(.*\)"$/\1/p' Cargo.toml | head -1)"
machine="$(uname -m)"
case "$machine" in
  x86_64) deb_arch=amd64 ;;
  aarch64) deb_arch=arm64 ;;
  *) echo "No package for $machine" >&2; exit 1 ;;
esac

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
root="$work/root"
install -Dm755 "$target/release/barebone" "$root/usr/bin/barebone"
install -Dm644 packaging/linux/app.barebone.desktop.desktop "$root/usr/share/applications/app.barebone.desktop.desktop"
install -Dm644 packaging/linux/app.barebone.mime.xml "$root/usr/share/mime/packages/app.barebone.mime.xml"
install -Dm644 assets/icon.png "$root/usr/share/icons/hicolor/512x512/apps/app.barebone.desktop.png"
install -Dm644 ../LICENSE "$root/usr/share/licenses/barebone/LICENSE"

glibc="$(objdump -T "$root/usr/bin/barebone" | grep -oE 'GLIBC_[0-9.]+' | sed 's/GLIBC_//' | sort -Vu | tail -1)"
if [ "$(printf '%s\n' "$glibc" "$MAX_GLIBC" | sort -V | tail -1)" != "$MAX_GLIBC" ]; then
  echo "This build needs glibc $glibc, newer than $MAX_GLIBC. Build on Ubuntu 24.04." >&2
  exit 1
fi
# A library outside this list would be missing on other systems, or has to be added to the dependencies below.
known='libwebkit2gtk-4\.1|libjavascriptcoregtk-4\.1|libsoup-3\.0|libgtk-3|libgdk-3|libgdk_pixbuf-2\.0|libpango-1\.0|libpangocairo-1\.0|libcairo|libcairo-gobject|libatk-1\.0|libgio-2\.0|libgobject-2\.0|libglib-2\.0|libdbus-1|libgcc_s|libm|libc|ld-linux[a-z0-9-]*'
extra="$(readelf -d "$root/usr/bin/barebone" | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p' | grep -vE "^($known)\.so" || true)"
if [ -n "$extra" ]; then
  echo "Unexpected libraries: $extra" >&2
  exit 1
fi

# The public key packages are signed with. The packages carry it, and the .deb also the address of the apt repository, so
# a downloaded one gets updates too, and removing Barebone removes both. Without the file there are no updates.
key="$here/packaging/linux/barebone-packages.asc"
if [ -f "$key" ] && [ "$deb_arch" = amd64 ]; then
  mkdir -p "$root/usr/share/keyrings"
  gpg --batch --yes --dearmor -o "$root/usr/share/keyrings/barebone.gpg" "$key"
  chmod 644 "$root/usr/share/keyrings/barebone.gpg"
  install -Dm644 packaging/linux/barebone.sources "$root/etc/apt/sources.list.d/barebone.sources"
fi

mkdir -p dist
size="$(du -sk "$root" | cut -f1)"
mkdir "$work/control"
cat > "$work/control/control" <<CONTROL
Package: barebone
Version: $version
Architecture: $deb_arch
Maintainer: Attila Csermely <acsermely@users.noreply.github.com>
Installed-Size: $size
Section: web
Priority: optional
Homepage: https://barebone.dev
Depends: libc6 (>= $glibc), libwebkit2gtk-4.1-0 (>= 2.40), libgtk-3-0t64 | libgtk-3-0, libdbus-1-3, libgcc-s1, speech-dispatcher, speech-dispatcher-espeak-ng
Recommends: gnome-keyring | org.freedesktop.secrets, libayatana-appindicator3-1, bluez, network-manager | iwd, pulseaudio-utils, gstreamer1.0-plugins-good, avahi-daemon
Suggests: evolution-data-server, geoclue-2.0
Description: Web apps in system webviews, with a native bridge
 Installs websites as apps with their own window, process and entry in the
 app list, and gives them access to the computer once you allow it.
CONTROL
tar --sort=name --owner=0 --group=0 --numeric-owner -C "$work/control" -czf "$work/control.tar.gz" ./control
tar --sort=name --owner=0 --group=0 --numeric-owner -C "$root" -czf "$work/data.tar.gz" .
echo 2.0 > "$work/debian-binary"
deb="$here/dist/barebone_${version}_${deb_arch}.deb"
rm -f "$deb"
(cd "$work" && ar rcD "$deb" debian-binary control.tar.gz data.tar.gz)
echo "$deb"

if command -v makepkg >/dev/null 2>&1; then
  mkdir "$work/arch"
  if [ -d "$root/usr/share/keyrings" ]; then
    mkdir -p "$root/usr/share/pacman/keyrings"
    mv "$root/usr/share/keyrings/barebone.gpg" "$root/usr/share/pacman/keyrings/barebone.gpg"
    gpg --batch --show-keys --with-colons "$key" | awk -F: '/^pub/ { p = 1 } /^fpr/ && p { print $10 ":4:"; p = 0 }' \
      > "$root/usr/share/pacman/keyrings/barebone-trusted"
    rm -r "$root/etc" "$root/usr/share/keyrings"
    cp packaging/linux/barebone.install "$work/arch/"
  fi
  # The same dependencies as the AUR recipe, which builds from source.
  {
    sed -n '/^# shared: begin/,/^# shared: end/p' packaging/aur/PKGBUILD
    printf 'pkgname=barebone\npkgver=%s\npkgrel=1\noptions=(!strip !debug)\n' "$version"
    if [ -f "$work/arch/barebone.install" ]; then echo 'install=barebone.install'; fi
    printf 'package() { cp -a %q/. "$pkgdir/"; }\n' "$root"
  } > "$work/arch/PKGBUILD"
  (cd "$work/arch" && PKGDEST="$here/dist" PKGEXT=.pkg.tar.zst makepkg --force --nodeps >/dev/null)
  ls "$here"/dist/barebone-"$version"-1-*.pkg.tar.zst
fi
