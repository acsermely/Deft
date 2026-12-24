# How Barebone works

Barebone is one ordinary Android app (no root, no custom ROM) that you set as your home screen. It runs web apps and lets them do what native apps do: read contacts, send texts, use Bluetooth and NFC, run in the background. The web apps never get Android permissions themselves. The launcher holds them and hands out access one capability at a time, after you agree.

```
Home screen (native: dot background, widget cards, recents dock, agent bar; all-apps page; pull-down search)
  -> one Android task per web app, each in its own WebView and WebView profile
       -> an installed website: its real address, its own files and CSP, plus the bridge client
       -> an app made with the agent: its files and the /_barebone/v1/ runtime, served by the launcher
       -> the bridge, which only that app's pages can talk to
  -> BridgeService -> bridge modules (contacts, files, calendar, alarms, notifications, NFC, Bluetooth, SMS, ...)
  -> Settings: what each app may do, and a log of what it did (a page bundled in the launcher, not an app)
```

Each app's page runs in its own renderer process. While an app is off screen its renderer has the lowest priority, so Android reclaims it before the launcher, unless the app holds a foreground service (audio, Bluetooth, location and so on) that keeps it running. While such a service runs the page is told it is visible, so an app that needs to know whether you are really looking at it asks `foreground.visible` or listens for `foreground.visibility`. If Android reclaims the renderer of an app that is off screen, the app's page is rebuilt the next time you open it; a renderer that crashes is handled as before.

When the phone runs low on memory, an app that is off screen and not running a foreground service also gives up its page, even if Android has not reclaimed its renderer yet. Each hidden page costs tens of megabytes, and under pressure Android would otherwise swap out the launcher itself, which makes Home slow. The cost is that the page starts again from scratch the next time you open the app, so anything it held (scroll position, typed text) is lost. Its bridge events wait in the queue until then, and its network sockets stop as they do when the page closes.

## One build, composed from modules

There is one build. Every phone feature the bridge offers lives in a bridge module under `android/bridge/<name>/`, with its own Kotlin code, its Android permissions and a `catalog.json` that lists its capabilities, methods and events. `android/app/bridge/modules.txt` lists the modules the app contains, one per line; `core` is always in. Gradle adds only those modules, and `scripts/build-bridge-docs.ts` merges only their catalogs into the catalog the app reads and the docs the agent reads. Leave a module out and its permissions, methods and docs are gone from the APK.

An app that declares a capability the build does not have is refused, wherever it comes from (a website, a folder, the agent).

## Two kinds of apps

**Websites.** Any `https` site installs as an app: tap **Add website** at the end of the home list and type its address, or open an install link (`https://barebone.dev/i#src=<address>`, `barebone://install?src=…`, `web+barebone:install?src=…`). Barebone fetches the page, follows its `<link rel="manifest">` and reads the standard web app manifest: `name`, `short_name`, `icons`, `start_url`, `scope`, `theme_color`, `background_color` and `display`. A site without a manifest still installs, with the page title, its icon (or `/favicon.ico`) and the whole origin as its scope. Only public `https` addresses are accepted: no IP addresses, `localhost` or `.local` names. The install sheet shows the name, icon and host, and is also where you approve: each capability the manifest declares is listed, ticked, with its reason. Install grants the ticked ones and Android then asks for all their permissions in one go. Special access is never granted there; you allow it from the app's card in Settings. After installing, the sheet opens the new app, except when the link was tapped inside another app (such as the Store): then it closes and you stay where you were.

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

Every bridge call is checked in the same order (`BridgeService`): the page's origin, then whether the method exists, then its arguments, then whether the manifest declares it, then whether you granted it. A call that fails any step is refused, and the refusal is logged too. The arguments are checked against the method's shape in the catalog, which lists every argument it takes; one it does not list is refused with `invalid_args` rather than ignored. The same shapes drive the docs the agent reads, the linter's checks on app code, and the stand-in bridge of the Agent's sandbox.

Some access is more sensitive:

- **Actions on your behalf.** An action that speaks or acts for you, such as opening a link in another app, sending a text or placing a call, goes straight through only right after you tapped something in that app. Otherwise a sheet shows what it wants to do, and you confirm. You can also require your fingerprint for these.
- **All your files.** By default an app reaches Downloads or one folder you pick. An app that lists `files.all` can use all of shared storage instead (on a computer, your home folder). You allow it on the install sheet with the rest; Android then opens its own **All files access** page once, where you turn on Barebone. Other apps' private data stays closed.
- **Special access.** The most powerful things, such as being the phone's browser or assistant, never appear on the consent screen. The app asks when it needs one, and you grant it on a separate launcher screen after unlocking the phone. Some can be held by only one app at a time. Special access you don't use gets a reminder after 30 days and is removed after 90.
- **Roles.** Barebone holds the home role and can be the default browser, assistant, SMS app and dialer. It passes each on to at most one web app of your choice.

Settings keeps a log of every call each app made, under Privacy & activity. It stays on the phone.
On a website's page in Settings, **Cached files → Clear** deletes only that site's saved copies of pages and files; sign-in, site data, permissions and the app itself stay.

### Network

An installed web app can build the apps the agent makes, when you grant it `apps.develop` (a high-risk capability, so its consent says what it can do). It lists, creates and reads those apps and stages file changes, and nothing it writes is live until it applies them: the changes are kept in a staging folder in the launcher's private storage, one per developing app and workspace. The bridge only reads, searches, writes and applies files; running and checking an app is the developing app's own job. `develop.apply` makes the staged version live without asking. Only when the manifest declares a capability the app did not have does it need a tap and open the launcher's own Apply screen, which names the new capabilities and says when the checks found errors (the files with their diffs, the lint result and the other capabilities are under Details); then it writes exactly what that screen showed, and only if you tap Apply there. The hosted agent applies a finished turn by itself, but keeps the changes waiting for your tap when its checks found errors, when they add a permission, or when it read a web page in that chat and the app already has permissions; Details on that card shows the code. If you press Stop, nothing opens: the changes so far are kept and go live when a later turn finishes. A model that starts repeating itself is cut off and asked again, twice at most, and a broken connection is retried. An app with an accessibility grant can neither read nor press anything in an app that declares `apps.develop`. The bridge has no undo: the hosted agent keeps the files it replaced itself (the last 10 changes per app, for a week) and writes them back through the same calls. It also lints in its own page with the launcher's linter, and previews and checks a draft in a frame on a separate site (`apps/draft`, at `draft.app.acsermely.hu` for the preview and `check.app.acsermely.hu` for the automatic checks, so one never disturbs the other): a service worker there serves the draft at its real paths with the CSP agent-made apps get, storage starts empty each time, and `window.barebone` is a sample device: sample contacts, messages, calendar entries, files, photos and Bluetooth devices, answered the way the bridge answers. Nothing is really sent, called or paid there. A payment, a send, a call or a sign-in ends as success or failure: the Preview asks the user which, and the agent's look at an app tries both. Bluetooth is real in a Preview when the app declares `ble.central` and the agent holds that permission. Calls whose permission the app does not declare are refused, and USB, local network, passkeys and launcher roles are not in the sample device, so those are tried in the app itself. The install gate still refuses a capability this build lacks, and applying never grants the changed app anything. An app cannot change itself, and it can reach only the files of agent-made apps, never websites, grants, keys or other launcher data.

A website reaches the network like any website. An app made with the agent may fetch from any `https` origin and load libraries straight from a CDN (pin the version in the URL). The bridge's `net.fetch` reads any public `https` URL without CORS limits and needs no capability. Reaching devices on your Wi-Fi needs `net.local`, and raw sockets to the internet need `net.sockets`.

### Running in the background

An app can run a background page when something happens while it is closed: an alarm, a push message, the network or charger changing, a text, a periodic timer. A website names the page and its triggers in its `barebone` member; an app made with the agent names a module in its manifest's `background`. Either way the app must hold the `background` capability. The page loads in a hidden WebView with the same bridge, theme and grants as the app window, with limits: at most 3 at once, 60 runs an hour, 30 seconds each. Anything that would show a screen or ask you something waits until the app is open. An app that needs to keep running, such as a run tracker, shows a notification with a Stop button (`foreground.start`).

### Standard web APIs

Location, camera and microphone use the normal browser APIs (`navigator.geolocation`, `getUserMedia`). The WebView's own permission prompts (camera, microphone, location, protected media, MIDI) never show; they open the same consent sheet as a bridge capability the first time, right after a tap in the app, and the answer is stored with the app's other grants. Browser notifications are turned off; apps post notifications through the bridge, so they look and behave like Android ones.

## The home screen

The home screen is native, not a web page, and has two pages. The first shows the time and date, your installed websites and the apps made with the agent (each sorted by name), and **Add website** at the end. Pinned to its bottom are the widget cards that apps send with `widgets.update`, a dock with the apps you opened last from home, and the agent bar: tap **Build something...** (or the mic) to open the agent. Swipe up or right and two hints show for a moment where the rest is: **Search** above and **Apps** to the right. Swipe left for all apps: websites, apps made with the agent and Android apps, with **Add website** at the top. **Barebone settings** is listed among the Android apps, sorted by name like them, so search finds it too; the gear at the top right of the page opens it as well. It has the Android system settings as one of its rows. Pull the first page down for the search sheet, which searches all of them; on the apps page, pull down when the list is at its top.

The colours come from the launcher theme (`theme.toml`). `shell.toml` sets the dock's corner radius and translucency (`dock_radius`, `dock_alpha`), whether the search field is centred (`search_center`), the home window colour (`wallpaper`), the launcher's text size (`type_scale`) and the number of dock slots (`recents_count`, 0 hides the dock). `home.toml` sets how far to pull for search and swipe up for the hints (`search_open_dp`, `agent_open_dp`) and the fraction of that past which each snaps open (`search_snap`, `agent_snap`). The knobs that are not in Settings (the dock's radius and translucency, the search and swipe-up distances and snaps) are set in the TOML editor under Settings > Advanced.

The setup screen goes one step at a time: make Barebone the home app, then the default browser, then build your first app. The two role steps can be skipped. Meanwhile it adds the two websites Barebone comes with: the Store (`https://store.app.acsermely.hu/`, which lists the sample apps) and the Agent. They need no install sheet, because installing a website grants nothing, and they also go into the recents dock. Without internet, Barebone tries again when the home screen starts; one you remove stays removed. **Build your first app** shows one consent sheet for what the Agent needs to sign in, build and work on your files (Android's All files access page follows), then opens it. It stays open after each Android prompt and moves on to the next step, even when becoming the home app brings the home screen up (the home screen sends you straight back), until you open the Agent or tap **Done** or **Not now**.

### The keyboard

When the on-screen keyboard opens, a web app's page gets only the space above it, like a native app. Its top bar stays where it is, and a text box at the bottom sits right above the keyboard.

### Link routing

As the default browser, Barebone routes every web link it receives in this order: a native app that Android approved for the link's address (verified, or turned on by you in the app's **Open by default** settings; on Android 11, any app that claims the address; never a browser), then the installed website whose scope contains the link (the narrowest scope wins), then the web app that holds the browser role, if any, and last the fallback browser. The fallback browser is Chrome when it is installed, else another installed browser; `links.toml` (`fallback_browser`, `open_in = "tab"` or `"browser"`) picks another one and whether it opens as a Custom Tab. Barebone opens it by its package name, so the link never comes back to Barebone. Links that Android verified for a native app never reach Barebone at all. Inside an app, a link within its own origin stays in the app, and anything else goes through the same order.

## The agent

The agent that writes apps is itself a web app: the hosted Agent sample (`samples/agent`), an ordinary website that setup installs (the Store lists it too). Ask it for an app in its Home chat and it creates the app, opens a tab for it and builds it there; when it is live, **Open** under the newest update starts it, once, and Back from the app returns to the chat. Up to three chats can work at once, each with its own Stop button and questions; you can move between tabs meanwhile, and a dot on a tab shows that its chat is working or needs you. Two chats never change the same app at the same time. It works on your files without asking about each change and keeps a copy of what it replaces or deletes, so **Undo** under an answer puts them back (for a week, up to the last 20 answers). It asks only when something is too big to keep a copy of. It asks once for all your files; without that it uses the folders you pick. **Ask before changes** in the chat settings shows every change and new website first. The launcher has no assistant of its own. The Agent talks to OpenRouter with your own key (an account that never bought credit starts on OpenRouter's free models), which it keeps encrypted with the phone's keystore, and it reaches the phone only through capabilities you granted, such as `apps.develop` above.

The home screen's agent bar is a shortcut to it (`ui/home/AgentLink`): tapping the bar opens the Agent with the cursor in the message box, the mic starts dictation, and swiping up just opens it. When the Agent is not installed, the bar opens its page in the Store; without the Store, it opens the install sheet for the Agent.

## Updates

Barebone comes from barebone.dev and not from a store, so it looks for its own updates (`update/AppUpdate`): once a day, and when you tap **Settings > About > Check for updates**. A new version shows a notification and a row at the top of Settings. Nothing is downloaded before you tap **Update to …**; then Android's own install screen asks. The first time, Android also asks you to allow Barebone to install apps. Android accepts only an update signed with the key of the installed app. Web apps cannot use this: opening an app package with `files.openWith` is refused.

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
