#!/usr/bin/env bash
# Builds the release binary, installs it as ~/.local/bin/barebone, and adds the service's desktop entry (with the
# barebone:// link handler). Each installed web app gets its own entry from the program itself, when it is installed.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$here"

if ! command -v cargo >/dev/null 2>&1; then
  export PATH="$HOME/.cargo/bin:$PATH"
fi
cargo build --release --locked
target="${CARGO_TARGET_DIR:-$here/target}"

bin_dir="$HOME/.local/bin"
data_home="${XDG_DATA_HOME:-$HOME/.local/share}"
apps_dir="$data_home/applications"
icon_dir="$data_home/icons/hicolor/512x512/apps"
mkdir -p "$bin_dir" "$apps_dir" "$icon_dir"
cp "$here/assets/icon.png" "$icon_dir/app.barebone.desktop.png"

# A new file, renamed into place: a running copy keeps the old file it has open.
new_bin="$bin_dir/.barebone.new.$$"
cp "$target/release/barebone" "$new_bin"
chmod 755 "$new_bin"
mv -f "$new_bin" "$bin_dir/barebone"

# The Exec path is quoted, and a % in it is doubled, as the Desktop Entry spec wants.
exec_path="$bin_dir/barebone"
quoted="\"$(printf '%s' "$exec_path" | sed -e 's/[\\"`$]/\\&/g' -e 's/\\/\\\\/g' -e 's/%/%%/g')\""

entry="$apps_dir/app.barebone.desktop.desktop"
new_entry="$entry.new.$$"
{
  echo "[Desktop Entry]"
  echo "Type=Application"
  echo "Name=Barebone"
  echo "Comment=Web apps in system webviews"
  echo "Exec=$quoted %u"
  echo "Icon=app.barebone.desktop"
  echo "StartupWMClass=app.barebone.desktop"
  echo "Categories=Network;"
  echo "MimeType=x-scheme-handler/barebone;"
  echo "NoDisplay=false"
} > "$new_entry"
mv -f "$new_entry" "$entry"

if command -v update-desktop-database >/dev/null 2>&1; then
  update-desktop-database "$apps_dir" || true
fi

echo "Installed $bin_dir/barebone and $entry"
