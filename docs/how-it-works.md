# How Deft works

Deft is one ordinary Android app (no root, no custom ROM) that you set as your home screen. It runs web apps (plain HTML, CSS and JavaScript) and lets them do what native apps do: read contacts, use Bluetooth and NFC, and run in the background. The web apps never get Android permissions themselves. The launcher holds them and hands out access one capability at a time, after you agree.

```
Home screen (one list of web apps and Android apps, search, widget cards, settings)
  -> one Android task per web app, each in its own WebView
       -> app files and the /_deft/v1/ runtime, served from inside the launcher
       -> the bridge, which only that app's page can talk to
  -> BridgeService: contacts, files, calendar, alarms, notifications, NFC, Bluetooth, USB, ...
  -> Dashboard: what each app may do, and a log of what it did
  -> Agent: an AI assistant inside the launcher that writes and edits web apps
```

## Two builds

Deft is built in two versions from the same code (Gradle product flavors `play` and `full`):

- **Deft**, for Google Play, leaves out what Play does not allow a launcher to have. Its APK does not even ask Android for those permissions: text messages, phone calls and call history, notification access, accessibility, the keyboard, usage stats, device admin, tap to pay, reading the whole photo library, location all the time, and All files access.
- **Deft Full**, from deft.fyi, has all of them. It keeps its bridge service running in the foreground, so incoming texts and calls reach it even when no app is open.

The bridge catalog marks what only the full build has, and each build ships its own copy, so the Play version's agent and docs never mention the rest. On the Play version, an app that declares one of those capabilities can't be installed: installing it from a link or saving it from the agent stops with **Needs Deft Full**, which names what the app wants and links to deft.fyi. An app that was installed before (for example by a full build on the same phone) still opens; the missing capabilities are dropped, calls to them fail with `unsupported`, and its dashboard page says it needs Deft Full.

## Each app is kept apart

- **Its own address.** An app made with the agent (or a sample bundled with the launcher) is served from `https://<id>.app.deft.internal`; an installed website runs from its real address instead (see [Installing any website](#installing-any-website)). Nothing at that address exists on the internet: the launcher answers those requests itself (`LocalOriginPathHandler`). The id comes from the author's signing key and the app id, so it stays the same across updates. A copy you edit gets a new id and starts with its own data.
- **Its own storage.** Each app gets a separate WebView profile: its own cookies, local storage, cache and service workers (`ProfileStore`). A service worker of an app made in Deft is served from the app's own files with the app's security policy, in the app window and the agent preview.
- **A strict content security policy.** Every response carries one (`CspBuilder`). By default an app can run only its own script files: no inline script, no `eval`, no frames, no network. It reaches a website only if its manifest lists it and you approved it.
- **It stays on its own page.** A link to another website asks you first; other link types are dropped, except phone, mail and SMS links, which open the matching app (`DeftNavigation`). File access, pop-up windows and downloads are off (`DeftWebViewConfig`).
- **The bridge answers one page only.** The connection between a page and the launcher is locked to that app's exact address, and replies go only to the frame that asked (`DeftJsBridge`).

## How an app gets access

An app lists what it needs in its `manifest.json`, with a short reason for each item, such as "Show your calendar events". When you install it, the consent screen shows that list and you tick what to allow. You can take any of it back later on the dashboard. If an app drops a capability from its manifest, it loses that access the next time it opens.

Every bridge call is checked in the same order (`BridgeService`): the page's address, then whether the method exists, then its arguments, then whether the manifest declares it, then whether you granted it. A call that fails any step is refused, and the refusal is logged too. The arguments are checked against the method's shape in `bridge-catalog.json`, which lists every argument it takes; one it does not list is refused with `invalid_args` rather than ignored, so a misspelt name fails loudly. The same shapes drive the docs the agent reads, the linter's checks on app code, and the fake bridge of the agent's `apps.verify` tests, which only emits events with their real fields.

Some access is more sensitive:

- **Actions on your behalf.** An action that speaks or acts for you, such as opening a link in another app, goes straight through only right after you tapped something in that app. Otherwise a sheet shows what it wants to do, and you confirm. In Deft Full the same goes for sending a text or placing a call, and you can also require your fingerprint for these.
- **Special access.** The most powerful things, such as being the phone's browser or assistant, never appear on the consent screen. The app asks when it needs one, and you grant it on a separate launcher screen after unlocking the phone. Some can be held by only one app at a time. Special access you don't use gets a reminder after 30 days and is removed after 90.
- **Launcher roles.** A web app can ask to be the phone's browser or assistant, one app at a time. Android lets only one app hold each role, and the user picks which web app gets it. Deft Full can also be the default SMS and phone app and pass those roles on to one web app of your choice.

The dashboard keeps a log of every call each app made. It stays on the phone.

### Running in the background

An app can register a background script, for example to react to an alarm or a change in the network (an installed website names a page on its own origin and its triggers in its manifest's `deft` member; the run loads that page from the site with the same bridge, theme and grants as its window). It runs in a hidden WebView with limits: at most 3 at once, 60 runs an hour, 30 seconds each, and each call still needs its grant. Anything that would show a screen or ask you something waits until the app is open. An app that needs to keep running, such as a run tracker, shows a notification with a Stop button.

### Things that stay standard web APIs

Location, camera and microphone use the normal browser APIs (`navigator.geolocation`, `getUserMedia`), allowed by the same grant screen. There is no separate bridge method for them. The WebView's own permission prompts (camera, microphone, location, protected media, MIDI) never show; for any app, installed websites included, they open the same consent sheet as a bridge capability the first time, right after a tap in the app. The answer is stored with the app's other grants, keyed by the app, and can be taken back on the dashboard. Browser notifications are turned off; apps post notifications through the bridge instead, so they look and behave like Android ones.

## Installing any website

Any `https` website installs as an app: tap **Add website** in the app list and type its address, or open an install link (`https://deft.fyi/i#src=<address>`, `deft://install?src=…`, `web+deft:install?src=…`) whose site has no `deft-package.json`. Deft fetches the page, follows its `<link rel="manifest">` and reads the standard web app manifest: `name`, `short_name`, `icons`, `start_url`, `scope`, `theme_color`, `background_color` and `display`. A site without a manifest still installs, with the page title, its icon (or `/favicon.ico`) and the whole origin as its scope. The install sheet shows the name, icon and host; installing grants nothing.

An installed website runs from its real address in its own WebView profile (its own cookies, storage, cache and service workers), keyed by its origin and scope. Deft does not copy its files, serve it locally or add a Content Security Policy; the site keeps its own. At the start of every page on the site's origin, Deft adds the bridge client (`window.deftBridge`), its WebView shims, and the launcher theme as `--deft-*` CSS variables in a `<style id="deft-theme-vars">` element (set on the root element instead when the site's CSP forbids inline styles). The `/_deft/v1/` components are not added; they are for apps made in Deft. The bridge answers only pages on the site's origin. Its manifest can carry one extra member, `deft`, with the capabilities it wants (each with a reason), background triggers and the page they run, and the file types it handles (see [Writing apps](writing-apps.md)). A capability this build does not have stops the install. Each time the app opens, Deft fetches the manifest again in the background (at most every 10 minutes), updates the name, icon and colours, and compares the `deft` member with the stored one: a new capability asks for consent the first time the app uses it, and a removed one loses its grant.

## The home screen

The home screen is a native list, not a web page: installed websites and bundled samples, then apps made with the agent, then Android apps, each sorted by name, with a search field over all of them. Widget cards that apps send with `widgets.update` sit above the list. Buttons along the top open the agent, the dashboard and Android settings, and **Add website** is at the end of the list. The colours come from the launcher theme (`theme.toml`); `shell.toml` has only `type_scale`, the launcher's text size.

The setup screen asks to make Deft the home app, then the default browser, and on Android 12 and later lists the installed apps that open web links themselves (domains Android verified for them or that you picked), each with a button to its **Open by default** page. The dashboard's Config tab opens the same screen.

### Web links

Deft can be the phone's default browser, and routes every web link it receives in this order: a native app that claims the link's address (not a browser), then the installed website whose scope contains the link (the narrowest scope wins), then the web app that holds the browser role, if any, and last the fallback browser. The fallback browser is Chrome when it is installed, else another installed browser; `links.toml` (`fallback_browser`, `open_in = "tab"` or `"browser"`) picks another one and whether it opens as a Custom Tab. Deft opens it by its package name, so the link never comes back to Deft. Links that Android verified for a native app never reach Deft at all. Inside an installed website, a link to its own origin stays in the app, and anything else goes through the same order.

## Installing and updating Deft packages

Apps can also be shared as Deft packages: plain hosted sites with a listing of their files. `scripts/deft.ts site` turns an app folder into a site with a `deft-package.json` listing every file with its sha256 and its size, optionally signed by a key (the sizes are part of what is signed). Installs from a link (`https://deft.fyi/i#src=<site address>` or `deft://install?src=…`) fetch that listing and the listed files, only over `https` from a public host name: local network, IP-address and `localhost` addresses are refused. Each request follows at most 3 redirects, and every redirect must stay on the site's origin and under the site's folder. All files must come from the site and match the listed hash and size: a file that arrives longer or shorter than listed is refused. Files under `/_deft/` are never installed; Deft serves its own runtime.

The first install pins the site (its address and folder, with the host name and scheme lowercased and a default port dropped), and its key too if the site is signed. A signed app's updates must be signed by the same key, and they may come from another site. An unsigned app's updates must come from the same site. Once an app has been seen signed, unsigned updates are refused. Downgrades are refused. The install runs in two steps. Deft first fetches only the listing, `manifest.json` and the icon, checks them (the manifest is read by the same parser the launcher opens apps with, so one it would refuse never reaches the sheet, and the app id must already be a folder name), and applies the key, site and downgrade rules, so a refused update fails before anything big downloads. The listed sizes must fit the app size limit (200 MB, or up to 2 GB for an app that declares `storage.large`) and leave 256 MB of phone storage free; an update also needs room for the installed copy and its old rollback copy, because the new rollback copy is built before the old one goes. Only after the user taps Install are the rest of the files streamed to a staging folder on disk (`filesDir/deft/staging/`), each hashed as it is written. Then the same linter developers run checks the staged files, and errors stop the install. Last, the pins are written and the staged folder is swapped in, with the old version kept for rollback; if the swap fails the old pins are put back. Once the swap has worked the install counts as done, even if tidying up afterwards fails. A failure before that leaves the old version working and the staging folder deleted. If the phone dies in the middle of the swap, the next start puts the old version back; leftovers from an interrupted download are deleted after a day.

The install sheet shows the host, "Signed · key" with the first 8 hex characters of the key's SHA-256, or "Not signed"; whether this is a new app or an update from one version to another; the download size and file count; each capability with its reason; and the network origins. The sheet itself grants nothing: you still allow capabilities on the consent screen, as for any app. Only a tap on Install in Deft's own window installs.

The sample apps are built into the launcher and can't be changed. To edit one, copy it to your apps first.

## The agent

The agent is part of the launcher, not a web app. It uses an OpenRouter-compatible API; the key is stored encrypted on the phone. It can write and edit apps and the launcher's settings, but you apply each change, and it can never grant an app any access.

Each tab in the agent panel is a workspace: Home, or one of your apps. A workspace keeps its conversations as sessions, saved on the phone (`filesDir/agent/sessions/`) at the end of every turn, so closing a tab or restarting the phone loses nothing. The line under the tabs shows the current session's name; tap it for that workspace's older sessions, or tap **New chat** for a clean one. A new chat is called "Session n" (the largest number so far plus one) and is saved, and named after your first message, once you send that message. Home has one session, which you can clear. An accent dot marks a session that finished or needs you while you were looking elsewhere. When Home hands work to an app, it puts the prompt in that app's input box for you to send; it never sends it for you. The **+** next to the tabs opens an empty tab: pick one of your apps, or make a new one with **New workspace** (you type the folder name). In Deft Full, app folders in `Documents/myapps` on shared storage show up in the same list. Picking one copies it into Deft's private storage and opens it; the original stays where it was. Android hides the files of folders that another install or app created, so the first time, picking one opens Android's All files access switch for Deft.

To check an app, the agent has a sandbox with a fake bridge (`apps.verify`, `apps.test`) and the visible Preview with the real one (`apps.preview`). Each Preview run is recorded in full (every bridge call and result, every event payload, every console line) to a file of the session that the agent searches instead of running again; it can replay those recorded events in the sandbox, and run code in the live Preview page (`apps.eval`) to check a guess against real device data. The agent opens the Preview for these calls and keeps it open, page state included, while they follow one another; when it moves on to another tool, answers or waits for you, the Preview slides back to the chat. A Preview you opened yourself stays open. A sandbox pass only shows the page logic works; the agent needs a Preview recording before it claims anything about real hardware. What the agent reads from a recording, the live page or the app's console output (`apps.debug`) is sent to your AI provider, and it can include your messages, contacts or location. So for an app that can reach personal data (contacts, files, calendar, location and similar), the first of these calls on that app in each session asks you first, naming that data; if you say no, the agent tests in the sandbox only. If the app later adds another such capability, it asks again. An app you have open outside the agent panel reloads when the agent changes its files, so you always test the current code.

## What Deft can't do

These are limits of stock Android, not missing features:

- **Separate Android identity per app.** All web apps live inside one Android app, so Android sees them as one. They are kept apart by address, storage, grants and the WebView profile instead.
- **Verified links for each app.** Android reads the list of links an app handles once, at install. Deft can't add a new website for every web app you install.
- **Two default browsers, assistants, SMS or phone apps.** Android allows one of each.
- **Phone identifiers.** Android doesn't give the IMEI, SIM serial or the real network hardware address to regular apps.
- **Other apps' private data.** Deft can't read, for example, the Gmail app's database.
- **Google-only services without Google.** Push through Google, the advertising ID and Play Integrity need Google Play services, which Deft doesn't use.

Some things were left out on purpose:

- **Wiping the phone or setting password rules.** In Deft Full, device admin access only lets an app lock the screen. One web app should never be able to erase your phone.
- **Access to all files.** An app gets the folders you pick, one at a time.
