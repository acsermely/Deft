#!/usr/bin/env bash
# Upload the assembled APK to R2 so the Cloudflare Pages landing can serve it. Pages will not host a 25 MB+
# file as a static asset.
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

# Stops here when wrangler is logged in to another Cloudflare account.
bun "$ROOT/scripts/wrangler.ts" --check

echo "Ensuring R2 bucket $BUCKET exists…"
bun "$ROOT/scripts/wrangler.ts" r2 bucket create "$BUCKET" 2>/dev/null || true

echo "Uploading $(basename "$FILE") → r2://$BUCKET/$KEY"
bun "$ROOT/scripts/wrangler.ts" r2 object put "$BUCKET/$KEY" --file "$FILE" --remote

echo "Done. The landing page serves it at /barebone.apk"
