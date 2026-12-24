#!/usr/bin/env bash
# Builds dist/Barebone.app: a menu-bar app (LSUIElement), ad-hoc signed. Inside are also the web apps' launcher and the
# library it loads, signed with the key of scripts/mac-signing.ts.
#
#   scripts/bundle-mac.sh             signs with ~/.deft-keys/mac-signing.pem (BAREBONE_SIGNING_KEY: another file)
#   scripts/bundle-mac.sh --dev-key   signs with a throwaway key in target/, for trying things out on this Mac
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$here"

if ! command -v cargo >/dev/null 2>&1; then
  export PATH="$HOME/.cargo/bin:$PATH"
fi

signing="$here/../scripts/mac-signing.ts"
key="${BAREBONE_SIGNING_KEY:-$HOME/.deft-keys/mac-signing.pem}"
BAREBONE_DEV_KEY=""
if [[ "${1:-}" == "--dev-key" ]]; then
  BAREBONE_DEV_KEY=1
  key="$here/target/dev-signing.pem"
  [[ -f "$key" ]] || bun "$signing" new-key "$key"
elif [[ ! -f "$key" ]]; then
  echo "No signing key at $key. Make one once with: bun scripts/mac-signing.ts new-key" >&2
  echo "Or pass --dev-key for a build that is only for this Mac." >&2
  exit 1
fi
BAREBONE_PUBLIC_KEY="$(bun "$signing" public "$key")"
export BAREBONE_PUBLIC_KEY BAREBONE_DEV_KEY
# The programs name their source files in error messages: without the folder of whoever builds this.
export RUSTFLAGS="${RUSTFLAGS:-} --remap-path-prefix=$HOME=~"

cargo build --release --workspace
# Only here a dynamic library: with it in Cargo.toml, every build would make one, and without link-time optimization.
cargo rustc --release --lib --crate-type cdylib

version="$(sed -n 's/^version = "\(.*\)"/\1/p' Cargo.toml | head -n 1)"
app="$here/dist/Barebone.app"
icon_src="$here/assets/icon.png"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

rm -rf "$app"
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources" "$app/Contents/Helpers" "$app/Contents/Frameworks"
cp "$here/target/release/barebone" "$app/Contents/MacOS/barebone"
cp "$here/target/release/barebone-launcher" "$app/Contents/Helpers/launcher"
cp "$here/launcher/launcher.entitlements" "$app/Contents/Resources/"
library="$app/Contents/Frameworks/libbarebone.dylib"
cp "$here/target/release/libbarebone.dylib" "$library"
# The linker names the library after the folder it was built in.
install_name_tool -id @rpath/libbarebone.dylib "$library" 2>/dev/null

# The icon is made only from a square PNG; without one the app keeps the generic icon.
icon_line=""
if [[ -f "$icon_src" ]]; then
  width="$(sips -g pixelWidth "$icon_src" | awk '/pixelWidth/ {print $2}')"
  height="$(sips -g pixelHeight "$icon_src" | awk '/pixelHeight/ {print $2}')"
  if [[ -n "$width" && "$width" == "$height" ]]; then
    iconset="$work/AppIcon.iconset"
    mkdir "$iconset"
    for size in 16 32 128 256 512; do
      sips -z "$size" "$size" "$icon_src" --out "$iconset/icon_${size}x${size}.png" >/dev/null
      sips -z "$((size * 2))" "$((size * 2))" "$icon_src" --out "$iconset/icon_${size}x${size}@2x.png" >/dev/null
    done
    iconutil -c icns "$iconset" -o "$app/Contents/Resources/AppIcon.icns"
    icon_line="  <key>CFBundleIconFile</key><string>AppIcon</string>"
  fi
fi

cat > "$app/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleIdentifier</key><string>app.barebone.desktop</string>
  <key>CFBundleName</key><string>Barebone</string>
  <key>CFBundleExecutable</key><string>barebone</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>${version}</string>
  <key>CFBundleVersion</key><string>${version}</string>
${icon_line}
  <key>LSMinimumSystemVersion</key><string>14.0</string>
  <key>LSUIElement</key><true/>
  <key>NSHighResolutionCapable</key><true/>
  <key>CFBundleURLTypes</key><array><dict>
    <key>CFBundleURLName</key><string>Barebone install link</string>
    <key>CFBundleURLSchemes</key><array><string>barebone</string></array>
  </dict></array>
  <key>UTExportedTypeDeclarations</key><array><dict>
    <key>UTTypeIdentifier</key><string>app.barebone.app-file</string>
    <key>UTTypeDescription</key><string>Barebone app</string>
    <key>UTTypeConformsTo</key><array><string>public.data</string></array>
    <key>UTTypeTagSpecification</key><dict>
      <key>public.filename-extension</key><array><string>barebone</string></array>
      <key>public.mime-type</key><array><string>application/vnd.barebone.app+zip</string></array>
    </dict>
  </dict></array>
  <key>CFBundleDocumentTypes</key><array><dict>
    <key>CFBundleTypeName</key><string>Barebone app</string>
    <key>CFBundleTypeRole</key><string>Viewer</string>
    <key>LSHandlerRank</key><string>Owner</string>
    <key>LSItemContentTypes</key><array><string>app.barebone.app-file</string></array>
  </dict></array>
  <key>NSCalendarsFullAccessUsageDescription</key><string>Web apps you allow can read and change your calendar.</string>
  <key>NSDesktopFolderUsageDescription</key><string>Web apps you allow can use your files.</string>
  <key>NSDocumentsFolderUsageDescription</key><string>Web apps you allow can use your files.</string>
  <key>NSDownloadsFolderUsageDescription</key><string>Web apps you allow can use your files.</string>
  <key>NSLocalNetworkUsageDescription</key><string>Web apps you allow can find and use devices on your network.</string>
  <key>NSContactsUsageDescription</key><string>Web apps you allow can read and change your contacts.</string>
  <key>NSPhotoLibraryUsageDescription</key><string>Web apps you allow can see your photos and videos.</string>
  <key>NSLocationUsageDescription</key><string>Web apps you allow can see where this Mac is.</string>
  <key>NSLocationWhenInUseUsageDescription</key><string>Web apps you allow can see where this Mac is.</string>
  <key>NSSpeechRecognitionUsageDescription</key><string>Web apps you allow can turn speech into text.</string>
  <key>NSBluetoothAlwaysUsageDescription</key><string>Web apps you allow can use Bluetooth devices near you.</string>
  <key>NSCameraUsageDescription</key><string>Web apps you allow can use the camera.</string>
  <key>NSMicrophoneUsageDescription</key><string>Web apps you allow can use the microphone.</string>
  <key>NSAppTransportSecurity</key>
  <dict>
    <key>NSAllowsLocalNetworking</key><true/>
  </dict>
</dict>
</plist>
PLIST

plutil -lint "$app/Contents/Info.plist"
codesign --force --sign - "$library"
# After codesign, which changes the file. In Resources, because codesign takes every file in Frameworks for code.
bun "$signing" sign "$library" "$key"
mv "$library.sig" "$app/Contents/Resources/"
codesign --force --sign - "$app/Contents/Helpers/launcher"
# Barebone.app itself loads no library of ours, so it does without the right to load any.
cp "$here/launcher/launcher.entitlements" "$work/app.entitlements"
/usr/libexec/PlistBuddy -c "Delete :com.apple.security.cs.disable-library-validation" "$work/app.entitlements"
codesign --force --sign - --options runtime --entitlements "$work/app.entitlements" "$app"
codesign --verify --strict "$app"
echo "Built $app (version $version)"
