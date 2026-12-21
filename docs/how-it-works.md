# How Barebone works

Barebone is one ordinary Android app (no root, no custom ROM) that you set as your home screen. It runs web apps and lets them do what native apps do: read contacts, send texts, use Bluetooth and NFC, run in the background. The web apps never get Android permissions themselves. The launcher holds them and hands out access one capability at a time, after you agree.

```
Home screen (native: clock and web apps, widget cards, recents dock, agent bar; all-apps page; pull-down search)
  -> one Android task per web app, each in its own WebView and WebView profile
       -> an installed website: its real address, its own files and CSP, plus the bridge client
       -> an app made with the agent: its files and the /_barebone/v1/ runtime, served by the launcher
       -> the bridge, which only that app's pages can talk to
  -> BridgeService -> bridge modules (contacts, files, calendar, alarms, notifications, NFC, Bluetooth, SMS, ...)
  -> Settings: what each app may do, and a log of what it did (a page bundled in the launcher, not an app)
  -> Agent: an assistant inside the launcher that writes, checks and edits apps
```

Each app's page runs in its own renderer process. While an app is off screen its renderer has the lowest priority, so Android reclaims it before the launcher, unless the app holds a foreground service (audio, Bluetooth, location and so on) that keeps it running. While such a service runs the page is told it is visible, so an app that needs to know whether you are really looking at it asks `foreground.visible` or listens for `foreground.visibility`. If Android reclaims the renderer of an app that is off screen, the app's page is rebuilt the next time you open it; a renderer that crashes is handled as before.

When the phone runs low on memory, an app that is off screen and not running a foreground service also gives up its page, even if Android has not reclaimed its renderer yet. Each hidden page costs tens of megabytes, and under pressure Android would otherwise swap out the launcher itself, which makes Home slow. The cost is that the page starts again from scratch the next time you open the app, so anything it held (scroll position, typed text) is lost. Its bridge events wait in the queue until then, and its network sockets stop as they do when the page closes.

## One build, composed from modules

There is one build. Every phone feature the bridge offers lives in a bridge module under `android/bridge/<name>/`, with its own Kotlin code, its Android permissions and a `catalog.json` that lists its capabilities, methods and events. `android/app/bridge/modules.txt` lists the modules the app contains, one per line; `core` is always in. Gradle adds only those modules, and `scripts/build-bridge-docs.ts` merges only their catalogs into the catalog the app reads and the docs the agent reads. Leave a module out and its permissions, methods and docs are gone from the APK.

An app that declares a capability the build does not have is refused, wherever it comes from (a website, a folder, the agent).

## Two kinds of apps

**Websites.** Any `https` site installs as an app: tap **Add website** at the end of the home list and type its address, or open an install link (`https://deft.fyi/i#src=<address>`, `barebone://install?src=…`, `web+barebone:install?src=…`). Barebone fetches the page, follows its `<link rel="manifest">` and reads the standard web app manifest: `name`, `short_name`, `icons`, `start_url`, `scope`, `theme_color`, `background_color` and `display`. A site without a manifest still installs, with the page title, its icon (or `/favicon.ico`) and the whole origin as its scope. Only public `https` addresses are accepted: no IP addresses, `localhost` or `.local` names. The install sheet shows the name, icon and host, and is also where you approve: each capability the manifest declares is listed, ticked, with its reason. Install grants the ticked ones and Android then asks for all their permissions in one go. Special access is never granted there; you allow it from the app's card in Settings. After installing, the sheet opens the new app, except when the link was tapped inside another app (such as the Store) or setup asked: then it closes and you stay where you were.

The manifest can carry one more member, `barebone`, with the capabilities the site wants (each with a reason), background triggers and the page they run, and the file types it opens (see [Writing an app](writing-apps.md)). The samples in `samples/` are websites like this, hosted at `https://<sample>.app.acsermely.hu/`.

A website runs from its real address. Barebone does not copy its files or change its Content Security Policy. At the start of every page on the site's origin, Barebone adds the bridge client (`window.barebone`), its WebView shims, and the launcher theme as `--bb-*` CSS variables in a `<style id="bb-theme-vars">` element (on the root element instead when the site's CSP forbids inline styles). Each time the app opens, Barebone fetches the manifest again in the background (at most every 10 minutes), updates the name, icon and colours, and compares the `barebone` member with the stored one: a new capability asks the first time the app uses it, and a removed one loses its grant.

**Apps made with the agent.** These live on the phone, in `filesDir/barebone/local/<folder>/`, with a Barebone manifest (`manifest.json` with `"barebone": 1`). The launcher serves them itself from `https://<id>.app.barebone.internal` (`LocalOriginPathHandler`); nothing at that address exists on the internet. The id is random and fixed when the app is first opened, so it never changes when the folder is renamed. The launcher also serves the `/_barebone/v1/` runtime there (bridge client, components, design tokens, the theme).

## Each app is kept apart

- **Its own storage.** Each app gets a separate WebView profile: its own cookies, local storage, cache and service workers (`ProfileStore`). A service worker of an app made with the agent is served from the app's own files with the app's security policy.
- **A content security policy for local apps.** Every response the launcher serves carries one (`CspBuilder`). An app made with the agent may run only script files (no inline script, no `eval`), may load scripts, styles, fonts, images, media and frames from its own origin or any `https:` origin, and may connect to any `https:` or `wss:` origin. Workers stay on its own origin, and Trusted Types guard every script URL. `WebAssembly` needs the `wasm` capability. Installed websites keep their own policy.
- **It stays on its own pages.** A link to another site goes through the link routing below; other link types are dropped, except phone, mail and SMS links, which open the matching app (`BareboneNavigation`). File access, pop-up windows and downloads are off (`BareboneWebViewConfig`).
- **The bridge answers one origin only.** The connection between a page and the launcher is locked to that app's exact origin and to the main frame, and replies go only to the page that asked (`BareboneJsBridge`).

## How an app gets access

An app lists what it needs, with a short reason for each item, such as "Show your calendar events". A website lists it in its manifest's `barebone` member and you approve the list on the install sheet, all at once, with Android's permissions right after. A capability the site adds later, or the camera, microphone and location of the standard web APIs, is asked at its first use instead: a consent sheet (even as the app opens), with Android's dialog straight after Allow. One you unticked, or answered **Not now**, is asked again only after a tap in the app. An app made with the agent shows the consent screen with the whole list when it first opens, and asks again for anything it adds later. You can take any of it back in Settings, on the app's page under Apps & permissions. If an app drops a capability from its manifest, it loses that access.

Every bridge call is checked in the same order (`BridgeService`): the page's origin, then whether the method exists, then its arguments, then whether the manifest declares it, then whether you granted it. A call that fails any step is refused, and the refusal is logged too. The arguments are checked against the method's shape in the catalog, which lists every argument it takes; one it does not list is refused with `invalid_args` rather than ignored. The same shapes drive the docs the agent reads, the linter's checks on app code, and the fake bridge of the agent's `apps.verify` sandbox.

Some access is more sensitive:

- **Actions on your behalf.** An action that speaks or acts for you, such as opening a link in another app, sending a text or placing a call, goes straight through only right after you tapped something in that app. Otherwise a sheet shows what it wants to do, and you confirm. You can also require your fingerprint for these.
- **Special access.** The most powerful things, such as being the phone's browser or assistant, never appear on the consent screen. The app asks when it needs one, and you grant it on a separate launcher screen after unlocking the phone. Some can be held by only one app at a time. Special access you don't use gets a reminder after 30 days and is removed after 90.
- **Roles.** Barebone holds the home role and can be the default browser, assistant, SMS app and dialer. It passes each on to at most one web app of your choice.

Settings keeps a log of every call each app made, under Privacy & activity. It stays on the phone.
On a website's page in Settings, **Cached files → Clear** deletes only that site's saved copies of pages and files; sign-in, site data, permissions and the app itself stay.

### Network

An installed web app can build the apps the agent makes, when you grant it `apps.develop` (a high-risk capability, so its consent says what it can do). It lists, creates and reads those apps and stages file changes, but nothing it writes is live: the changes are kept in a staging folder in the launcher's private storage, one per developing app and workspace, and the app can preview them in a sandbox (in a throwaway browser profile, with the bridge and only the grants the installed app already has; a capability only the staged manifest declares is not granted). `develop.verify` loads the staged app off screen (the installed app's real origin and CSP, a throwaway profile, a bridge that answers from the grants it already has and reaches nothing on the phone), runs its `*.test.js` files and returns the console errors, layout warnings, rendered text and test results, with no tap and no screen. `develop.debug` reads (and can clear) the app's console and failed-load log, which the real app and the preview both fill. `develop.apply` opens the launcher's own Apply screen with the diff, the lint result and the capabilities the manifest declares (new ones marked), and writes exactly what that screen showed only if you tap Apply there. It needs a tap in the app's page, the install gate still refuses a capability this build lacks, and applying never grants the changed app anything. An app cannot change itself, and it can reach only the files of agent-made apps, never websites, grants, keys or other launcher data.

A website reaches the network like any website. An app made with the agent may fetch from any `https` origin and load libraries straight from a CDN (pin the version in the URL). The bridge's `net.fetch` reads any public `https` URL without CORS limits and needs no capability. Reaching devices on your Wi-Fi needs `net.local`, and raw sockets to the internet need `net.sockets`.

### Running in the background

An app can run a background page when something happens while it is closed: an alarm, a push message, the network or charger changing, a text, a periodic timer. A website names the page and its triggers in its `barebone` member; an app made with the agent names a module in its manifest's `background`. Either way the app must hold the `background` capability. The page loads in a hidden WebView with the same bridge, theme and grants as the app window, with limits: at most 3 at once, 60 runs an hour, 30 seconds each. Anything that would show a screen or ask you something waits until the app is open. An app that needs to keep running, such as a run tracker, shows a notification with a Stop button (`foreground.start`).

### Standard web APIs

Location, camera and microphone use the normal browser APIs (`navigator.geolocation`, `getUserMedia`). The WebView's own permission prompts (camera, microphone, location, protected media, MIDI) never show; they open the same consent sheet as a bridge capability the first time, right after a tap in the app, and the answer is stored with the app's other grants. Browser notifications are turned off; apps post notifications through the bridge, so they look and behave like Android ones.

## The home screen

The home screen is native, not a web page, and has two pages. The first shows the time and date, your installed websites and the apps made with the agent (each sorted by name), and **Add website** at the end. Pinned to its bottom are the widget cards that apps send with `widgets.update`, a dock with the apps you opened last from home, and the agent bar: tap **Build something...** (or the mic) to open the agent, or swipe up from the dock. Swipe left for all apps: websites, apps made with the agent and Android apps, with **Add website** at the top. **Barebone settings** and **Barebone agent** are listed among the Android apps, sorted by name like them, so search finds them too; the gear at the top right of the page opens it as well. It has the Android system settings as one of its rows. Pull the first page down for the search sheet, which searches all of them.

The colours come from the launcher theme (`theme.toml`). `shell.toml` sets the dock's corner radius and translucency (`dock_radius`, `dock_alpha`), whether the search field is centred (`search_center`), the home window colour (`wallpaper`), the launcher's text size (`type_scale`) and the number of dock slots (`recents_count`, 0 hides the dock). `home.toml` sets how far to pull for search and swipe for the agent (`search_open_dp`, `agent_open_dp`) and the fraction of that past which each snaps open (`search_snap`, `agent_snap`). The knobs that are not in Settings (the dock's radius and translucency, the search and agent open distances and snaps) are set in the TOML editor under Settings > Advanced.

The setup screen goes one step at a time: make Barebone the home app, then the default browser, then add the Store (`https://store.app.acsermely.hu/`, which lists the sample apps) through the install sheet. Each step can be skipped. It stays open after each Android prompt and moves on to the next step, even when becoming the home app brings the home screen up (the home screen sends you straight back), until you tap **Done** or **Not now**.

### Link routing

As the default browser, Barebone routes every web link it receives in this order: a native app that claims the link's address (not a browser), then the installed website whose scope contains the link (the narrowest scope wins), then the web app that holds the browser role, if any, and last the fallback browser. The fallback browser is Chrome when it is installed, else another installed browser; `links.toml` (`fallback_browser`, `open_in = "tab"` or `"browser"`) picks another one and whether it opens as a Custom Tab. Barebone opens it by its package name, so the link never comes back to Barebone. Links that Android verified for a native app never reach Barebone at all. Inside an app, a link within its own origin stays in the app, and anything else goes through the same order.

## The agent

The agent is part of the launcher, not a web app. It uses an OpenRouter-compatible API (endpoint and model in `agent.toml`); the key is stored encrypted on the phone. It can write and edit apps and the launcher's settings, but you apply each change, and it can never grant an app any access. Every change it applies is linted on the phone with the same linter developers run (`BareboneLintEngine`).

The agent has its own screen, opened from the home screen's agent bar, from an agent notification or from **Barebone agent** in the app list. Its chat is a web page bundled in the launcher with no network access: model calls, the API key and the tools stay native. Assistant replies render Markdown, and the mic uses Android's speech recognizer.

Each tab in the agent is a workspace: Home, or one of your apps. A workspace keeps its conversations as sessions, saved on the phone (`filesDir/agent/sessions/`) at the end of every turn, so closing a tab or restarting the phone loses nothing. The line under the tabs shows the current session's name; tap it for older sessions, or tap **New chat** for a clean one. When Home hands work to an app, it puts the prompt in that app's input box for you to send; it never sends it for you. The **+** next to the tabs opens an empty tab: pick one of your apps, or make a new one with **New workspace**. App folders in `Documents/myapps` on shared storage show up in the same list; picking one copies it into Barebone's private storage and opens it. The first time, Android's All files access switch opens, because Android hides folders another install created.

To check an app, the agent has a sandbox with a fake bridge (`apps.verify`, `apps.test`) and the visible Preview with the real one (`apps.preview`). In the sandbox the page's `net.fetch` reaches the web only while the agent's web setting is on, and so do the agent's own `web.fetch` and `net.test`. Each Preview run is recorded in full (every bridge call and result, every event payload, every console line) to a file the agent searches instead of running again; it can replay those events in the sandbox, and run code in the live Preview page (`apps.eval`). A sandbox pass only shows the page logic works; the agent needs a Preview recording before it claims anything about real hardware. What the agent reads from a recording, the live page or the app's console (`apps.debug`) is sent to your AI provider, and it can include your messages, contacts or location. So for an app that can reach personal data, the first of these calls in each session asks you first, naming that data; if you say no, the agent tests in the sandbox only. An app you have open outside the agent reloads when the agent changes its files.

## What Barebone can't do

These are limits of stock Android, not missing features:

- **Separate Android identity per app.** All web apps live inside one Android app, so Android sees them as one. They are kept apart by origin, storage, grants and the WebView profile instead.
- **Verified links for each app.** Android reads the list of links an app handles once, at install. Barebone can't add a new website for every web app you install.
- **Two default browsers, assistants, SMS or phone apps.** Android allows one of each.
- **Phone identifiers.** Android doesn't give the IMEI, SIM serial or the real network hardware address to regular apps.
- **Other apps' private data.** Barebone can't read, for example, the Gmail app's database.
- **Google-only services without Google.** Push through Google, the advertising ID and Play Integrity need Google Play services, which Barebone doesn't use.

Some things were left out on purpose:

- **Wiping the phone or setting password rules.** Device admin access only lets an app lock the screen. One web app should never be able to erase your phone.
- **Access to all files.** An app gets the folders you pick, one at a time.
