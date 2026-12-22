# Getting started

This repo builds a **debug APK you sideload**. Run it on an **emulator** or a **physical phone** with USB debugging. Android Studio is the easiest way in; `./gradlew` is the same build without the GUI.

There is one build. The debug package is `app.barebone.debug` (release `app.barebone`). Which phone features it contains is set by `android/app/bridge/modules.txt` (see [how-it-works.md](how-it-works.md#one-build-composed-from-modules)).

## 1. Prerequisites

- **Android Studio** with the Android SDK. Install from the SDK Manager:
  - **SDK Platforms:** Android 15 (API 35). The project compiles and targets SDK 35, min SDK 30.
  - **SDK Tools:** Build-Tools 35+, Platform-Tools (`adb`), Android Emulator, and an API 35 system image if you want an emulator ("Google APIs" images have fewer GMS surprises than "Google Play").
- **JDK 17 or 21** for Gradle. Studio's bundled JBR works. Newer JDKs (e.g. 26) can fail the Gradle 8.9 build.
- **Bun** for `scripts/check.ts`, `tools/barebone-lint` and the other repo scripts.

`android/local.properties` must point at your SDK. Studio writes it on first open; it is gitignored.

```
sdk.dir=/path/to/Android/Sdk
```

Typical paths: Linux `~/Android/Sdk`, macOS `~/Library/Android/sdk`.

## 2. Open and build

1. Android Studio → **Open** → select the **`android`** folder, not the repo root.
2. Wait for Gradle sync. The first one downloads Gradle 8.9 and dependencies.
3. If sync complains about Java: **Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK** → a 17 or 21 runtime.

From a terminal:

```bash
cd android && ./gradlew :app:assembleDebug
```

If the terminal build picks the wrong JDK, set `org.gradle.java.home=/path/to/jdk-21` in `~/.gradle/gradle.properties`.

The APK includes a baseline profile (`android/app/src/main/baseline-prof.txt`), which the installed app uses to start faster, so a sideloaded build needs no extra step.

## 3. Something to run on

**Emulator.** Tools → Device Manager → Create Device → a Pixel with an API 35 image. NFC, Bluetooth, SMS and real calls do not work on a typical emulator; the launcher UI, contacts, files, calendar and geolocation do.

**Phone** (needed for NFC, Bluetooth, SMS and calls):

1. Settings → About phone → tap **Build number** seven times.
2. Developer options → **USB debugging** on.
3. Plug in, unlock, accept the prompt, then check:

```bash
adb devices
```

You want `device`, not `unauthorized`. (`adb` is in `platform-tools/` under your SDK if it is not on your PATH.)

## 4. Run and set as Home

Click **Run** (▶) with the `app` configuration, or:

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

The debug package is `app.barebone.debug`.

Make it the Home app: tap **Set as home app** when Barebone opens, press **Home** and choose Barebone, or Settings → Apps → Default apps → Home app. Until it is the Home app, Barebone asks each time you open it; **Not now** skips it for that time. The same screen offers to make Barebone the default browser and ends with **Build your first app**, which opens the Agent. The Agent and the Store, from which you install the sample apps, are added by themselves while setup is open (this needs internet). The all-apps page (swipe left on home) still has Settings and every other Android app; to undo, pick the stock launcher in the same setting.

## 5. Install a sample

The samples in `samples/` are plain websites with a web app manifest and a `barebone` member. They are hosted at `https://<sample>.app.acsermely.hu/`; nothing is built into the APK.

1. On the home screen, tap **Add website** at the end of the list and type a sample's address, such as `https://calendar.app.acsermely.hu/`.
2. Open it. The first time it uses a phone feature (contacts, files, calendar…), Barebone asks, right after your tap. Tap **Allow** and accept the Android dialogs:
   - **Files**: pick a folder (`files.pickTree`).
   - **Calendar**: calendar.
3. To make your own app, ask the Agent (tap **Build something...** at the bottom of the home screen) and describe the app.

What to try:

| Sample | Check |
| --- | --- |
| Contacts | List, search, create, edit, delete; Call and Message open the phone's own dialer and messages app; revoke the grant in Settings and the list fails |
| Files | Pick a folder; browse, open with, share, rename, copy, delete; photo picker |
| Calendar | Month grid, create/edit/delete events |
| Three TPS | Three.js touch game |
| Agent | Sign in to OpenRouter (or paste a key); ask it to find and summarise files, then to edit one: it changes at once and **Undo** under the answer puts it back; ask for a new app: it gets its own tab and **Open** starts it once it is live; ask for a change to an app: it goes live by itself and **Undo** takes it back; leave the app mid-answer and get a notification when it finishes |

**Barebone settings** (in the all-apps list, or search for it) shows each app's grants, and under Privacy & activity a chronological log of bridge calls and WebView permission requests.

To host the samples yourself: `bun scripts/build-samples-site.ts` builds `build/samples-site/`, and `bun scripts/wrangler.ts deploy` publishes it to the Worker in `wrangler.toml`. That script refuses to run unless wrangler is logged in to the `account_id` in `wrangler.toml`, so put your own account id (and hostnames) there first.

To try them locally, run `bun scripts/build-samples-site.ts && bunx --bun wrangler dev` and open `http://localhost:8787/` in a desktop browser (each sample is also at `http://<sample>.localhost:8787/`). Barebone itself installs only from public `https` addresses, so a phone cannot install from your computer's LAN address. The one exception is the debug build on the emulator, which accepts `http://10.0.2.2:8787/<sample>/` (the host machine). Those path addresses all share one origin, so install only one sample from it at a time.

## 6. Developing apps

See [writing-apps.md](writing-apps.md): the manifest, capabilities, the bridge, the `/_barebone/v1/` runtime, lint, and how to get an app onto the phone.

## 7. Debugging a crash

Open **Logcat** in Studio (View → Tool Windows → Logcat), filter to `app.barebone.debug` and `level:ERROR`, reproduce, and look for `FATAL EXCEPTION`. The first `at app.barebone…` line is usually the cause. From a terminal: `adb logcat -s AndroidRuntime`.

## 8. Common failures

| Symptom | Fix |
| --- | --- |
| Gradle: SDK 35 missing | SDK Manager → Android 15 (API 35) |
| Gradle: unsupported Java | Gradle JDK 17 or 21 |
| `adb devices` empty | Data-capable cable, unlock, accept the prompt |
| `unauthorized` | Revoke USB debugging authorizations on the phone, replug |
| Home button opens the old launcher | Set the default Home app (step 4) |
| An app says **Cannot install** | It declares a capability this build does not have (see `modules.txt`) |
| No SMS / calls | Use a real phone with a SIM |

## 9. Google Play services

Barebone does not need Google Play services (GMS). If they are installed, they keep sending their own telemetry, which the launcher can't see or stop; Settings says so. `scripts/debloat.sh` is an optional ADB helper that disables GMS packages (dry run by default). It does not touch OEM or baseband telemetry.

Some features use GMS when it is there: passkeys go through whatever passkey provider the phone has, often Google Password Manager.

## 10. Uninstall

If Barebone is the default SMS app or dialer, switch those back first, then:

```bash
adb uninstall app.barebone.debug
```
