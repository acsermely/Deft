<!-- GENERATED from android/app/bridge/js-bridge/special.md. Do not edit. -->
# JS bridge: special grants: default browser and assistant roles

<!-- generated:methods -->
Complete shapes: any other argument fails with `invalid_args`, and payloads have no other field. `?` optional; untyped means string.

- `role.browser` (special): Be the phone's browser: tapped http/https links reach the app as data (special, one app at a time, asks later; Android also asks to make the launcher the default browser).
  - event `intents.viewReceived` `{type, url?, items: {id, name, mime, size}[]}`
- `role.assistant` (special): Be the phone's assistant: holding Home or the assist gesture opens the app (special, one app at a time, asks later; the user also picks the launcher as digital assistant app).
  - event `assist.invoked` `{source}`
<!-- /generated -->

## Arguments and behaviour

Use `call(method, args)` from `/_deft/v1/bridge.js`. Basics, errors and events: `skill.read name=js-bridge/basics`.

These are the launcher roles an app can hold. Only one app at a time can hold each one, and the user grants it from the app's card on the dashboard. Other special grants, such as clipboard watching, installed-app lists and other accounts, are described in their own groups (`skill.read name=js-bridge/device` and `js-bridge/system`).

- browser role (`role.browser`, SPECIAL, one app at a time; no methods): the user grants it from the app's card on the dashboard, and the same sheet asks Android to make Deft the default browser (on a phone that does not offer this, the sheet says so). From then on, an `http` or `https` link the user opens from another app opens your app and arrives as event `intents.viewReceived` `{type: "url", url, items: []}` (queued until you subscribe; at most 8 KiB, longer or other links are not passed on). The link is data only: your page is never navigated to it and the same-origin rule stays, so show it, fetch it (with `network.open`) or hand it on with `intents.open`. Links the launcher opens itself (outside links in any app, `intents.open`) never come back to you: they go to another browser. Revoking the grant or removing the app turns the launcher's browser entry off, and Android goes back to another browser; the user can also pick another browser in Android Settings under Default apps.
- assistant role (`role.assistant`, SPECIAL, one app at a time; no methods): the user grants it from the app's card on the dashboard, and the same sheet asks Android to make Deft the digital assistant app. Most phones only let the user pick that in Android Settings under Default apps, Digital assistant app; the sheet sends them there, and says so when the phone does not list the launcher. From then on, holding the Home button, the assistant gesture or the assistant button opens your app with event `assist.invoked` `{source}` (queued until you subscribe). `source` is `assist-gesture` when it came from Android's assistant gesture or button, which only the system can start, and `intent` when it came through the launcher's assist entry (phones that start an activity for the assistant): any installed app can start that one too, so never treat `intent` as proof that the user asked, and do nothing sensitive on it without the user's own tap. You get no screen content and no voice; listen with `speech.recognize` (capability `speech.recognize`) if you need it. While the launcher is the assistant, Android also makes it the phone's default speech recognizer: it hands every request on to another installed recognizer, so speech to text keeps working in other apps (that needs the launcher's own microphone permission). Revoking the grant or removing the app turns the launcher's assistant off, and Android goes back to another assistant; the user can also pick another one under Default apps.
