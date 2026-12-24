# Barebone

**Your phone, your apps, your rules.**

Barebone replaces your Android home screen with one where apps are yours to shape. Want a tracker, a dashboard or a tool that no store sells? Describe it, and the built-in assistant makes it for you, right on the phone. Like a website? Install it as an app.

These aren't toys. Apps in Barebone can read your contacts and calendar, talk to Bluetooth and NFC devices, send texts, and work with your files, like the apps you'd install from a store. They only do it after you say yes.

## Why you'll like it

- **Make the app you actually want.** Tell the assistant what you need and watch it appear on your home screen. Ask for changes until it's right.
- **Any website is an app.** Add a site by its address. If its manifest asks for phone features, you decide which it gets.
- **You decide what every app can touch.** Each app says what it needs and why, and asks the first time it uses it. Say no and it doesn't get it. Change your mind later with one tap.
- **No surprises.** Nothing acts for an app without your OK. Settings shows what each app is allowed to do and keeps a log of everything it did.
- **Apps can't snoop on each other.** Every app lives in its own sealed space, apart from the others.
- **Still your Android phone.** Your regular apps are all there, in one searchable list with your web apps.
- **Nothing to hack.** It's one ordinary app. No rooting, no custom software, no voided warranty.
- **Share what you build.** Host an app as a plain website and share the link. Anyone with Barebone can install it from there. An app the agent made can also be sent as a file: **Share app** makes a `.barebone` file that opens in Barebone on another phone or a computer.
- **Sample apps to start with.** Barebone comes with the Store, where you can add more apps: calendar, contacts, files, a run tracker and a game.

## Learn more

- [Getting started](docs/GETTING_STARTED.md): put it on a phone or emulator.
- [How it works](docs/how-it-works.md): how apps are kept apart, how access is granted, and what Android doesn't allow.
- [Writing an app](docs/writing-apps.md): a website with a `barebone` member, or an app made with the agent. Coding agents can use the `barebone-app` skill ([llms.txt](https://barebone.dev/llms.txt)).

Contributing? `bun scripts/check.ts` runs the unit tests and every check; add `--device` to also run the tests on a connected phone (this can wipe the debug app's data).
