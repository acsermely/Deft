#!/usr/bin/env bash
# Upload the assembled APK to R2 so the Cloudflare Pages landing can serve it. Pages will not host a 25 MB+
# file as a static asset. Installed copies find the update in Barebone-android.json.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

RELEASE="$ROOT/android/app/build/outputs/apk/release/app-release.apk"
DEBUG="$ROOT/android/app/build/outputs/apk/debug/app-debug.apk"

if [[ -f "$RELEASE" ]]; then
  FILE="$RELEASE"
elif [[ -f "$DEBUG" && "${1:-}" == "--debug" ]]; then
  # A debug build is signed with another key, so phones cannot update to or from it: only when asked for.
  FILE="$DEBUG"
  echo "Using the debug APK: $FILE"
else
  echo "No release APK found. Build one first:" >&2
  echo "  cd android && ./gradlew :app:assembleRelease   (or pass --debug to upload a debug build)" >&2
  exit 1
fi

# Internal names of the deployed bucket and key; nobody downloading sees them.
BUCKET="deft-apk"
KEY="deft.apk"

cd "$ROOT/web"

# What Gradle wrote next to the APK about it.
read -r CODE VERSION < <(bun -e 'const e = (await Bun.file(process.argv[1]).json()).elements[0]; console.log(e.versionCode, e.versionName)' "$(dirname "$FILE")/output-metadata.json")
if [[ "$FILE" == "$RELEASE" ]]; then
  LIVE="$(mktemp)"
  trap 'rm -f "$LIVE"' EXIT
  STATUS="$(curl -sS -o "$LIVE" -w '%{http_code}' https://barebone.dev/download/Barebone-android.json)"
  case "$STATUS" in
    200)
      PUBLISHED="$(bun -e 'console.log((await Bun.file(process.argv[1]).json()).versionCode)' "$LIVE")"
      if (( CODE <= PUBLISHED )); then
        echo "versionCode $PUBLISHED is published: raise it in android/app/build.gradle.kts (this APK has $CODE) and build again" >&2
        exit 1
      fi
      ;;
    404) echo "First release with update information" ;;
    *) echo "Could not read the published version: Barebone-android.json answered $STATUS" >&2; exit 1 ;;
  esac
  # The download page's address carries the version, so an old one would serve Cloudflare's copy of the old APK.
  grep -q "^const version = '$VERSION';" src/lib/content.ts || { echo "Set version to $VERSION in web/src/lib/content.ts, and deploy the site after this" >&2; exit 1; }
fi

# Stops here when wrangler is logged in to another Cloudflare account.
bun "$ROOT/scripts/wrangler.ts" --check

echo "Ensuring R2 bucket $BUCKET exists…"
bun "$ROOT/scripts/wrangler.ts" r2 bucket create "$BUCKET" 2>/dev/null || true

echo "Uploading $(basename "$FILE") → r2://$BUCKET/$KEY"
bun "$ROOT/scripts/wrangler.ts" r2 object put "$BUCKET/$KEY" --file "$FILE" --remote

if [[ "$FILE" == "$RELEASE" ]]; then
  # After the APK, so the update never names one that is not there yet. android's update/AppUpdate.kt reads it.
  INFO="$(dirname "$FILE")/Barebone-android.json"
  printf '{"versionCode":%s,"version":"%s","sha256":"%s"}\n' "$CODE" "$VERSION" "$(shasum -a 256 "$FILE" | cut -d' ' -f1)" > "$INFO"
  bun "$ROOT/scripts/wrangler.ts" r2 object put "$BUCKET/Barebone-android.json" --file "$INFO" --remote
fi

echo "Done. The landing page serves it at /barebone.apk"
