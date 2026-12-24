# Barebone landing

SvelteKit + Tailwind + daisyUI. The homepage is **prerendered** (SSR at build). `/barebone.apk` is an **SSR** Pages Function that streams the package from R2.

```sh
cd web
bun install
bun run dev          # http://localhost:5173 — local APK from android/app/build/outputs
bun run build
bun run deploy       # checks the Cloudflare account, then wrangler pages deploy
```

`dev` and `build` first run `scripts/build-app-skill.ts`, which writes the coding-agent skill to `static/skill/` (git-ignored; `barebone-app/` and `barebone-app.tar.gz`) and so serves it at `/skill/`. `static/llms.txt` announces it.

Cloudflare Pages settings if you use Git integration:

| Field | Value |
| --- | --- |
| Root directory | `web` |
| Framework | SvelteKit |
| Build command | `npm run build` |
| Build output | `.svelte-kit/cloudflare` |
| Compatibility flags | `nodejs_compat`, `nodejs_als` |

The debug APK is larger than Pages’ 25 MB static-file cap. After the first Pages deploy, publish the binary:

```sh
./scripts/publish-apk.sh
```

It uploads the release APK and `Barebone-android.json`, which names the version for the updater in the app. Before each release, raise `versionCode` and `versionName` in `android/app/build.gradle.kts`, set the same version in `src/lib/content.ts` and build again: installed copies only move to a higher `versionCode`, and the script refuses one that is not higher than the published one. Deploy the site after it, so the download page links to the new version.

`./scripts/publish-desktop.sh` builds and uploads the desktop version for the system it runs on: run it once on a Mac and once on Linux. `/download/<file>` serves them, and the download page (`/download`) and the install page (`/i`) offer only the ones that are uploaded. For the Mac and Linux they show `curl -fsSL https://barebone.dev/install.sh | sh` (`static/install.sh`). On a Mac it puts `Barebone.app` into Applications; without the browser's download mark, macOS should not block it. On Linux it adds Barebone's own package repository to apt or pacman and installs it from there, so updates come with the system's.

On a Mac, raise `version` in `desktop/Cargo.toml` before each release: installed copies only move to a higher version, and the script refuses to publish the same one twice. It uploads the zip and `Barebone-mac.json`, which names the version for the updater. It needs the key that signs both the update and the library inside `Barebone.app`, `~/.deft-keys/mac-signing.pem`. `desktop/README.md` says how to make it and why to back it up.

### Linux package repositories

`publish-desktop.sh` on Linux also signs the apt and pacman repositories and uploads them; `/linux/` serves them. Run it on Arch (it needs `makepkg` and `repo-add`). Before each release, raise `version` in `desktop/Cargo.toml`: installed copies only move to a higher version, and the script refuses to publish the same one twice.

It needs a signing key, made once:

```sh
gpg --quick-generate-key "Barebone packages" ed25519 sign never
gpg --armor --export "Barebone packages" > desktop/packaging/linux/barebone-packages.asc   # the public half, committed
gpg --armor --export-secret-keys "Barebone packages"                                       # the secret half: back it up, never commit it
```

Without the secret key there are no more updates: everyone would have to run the install command again. To replace the key while you still have it, add the new public key after the old one in `barebone-packages.asc` and publish, so installed copies learn it. Once people have updated, put the new key first, which makes it the one that signs.

The APK script creates the `deft-apk` R2 bucket (binding `APK` in `wrangler.toml`) and uploads `deft.apk`. Optional Pages secret `APK_DOWNLOAD_URL` redirects instead, if you host the file elsewhere.
