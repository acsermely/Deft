# Deft

**Your phone, your apps, your rules.**

Deft replaces your Android home screen with one where apps are yours to shape. Don't like how your messages app works? Change it. Want a tracker, a dashboard or a tool that no store sells? Describe it, and the built-in assistant makes it for you, right on the phone.

And these aren't toys. Apps in Deft can read your contacts and calendar, talk to Bluetooth and NFC devices, and work with your files, just like the apps you'd install from a store. They only do it after you say yes.

Deft comes in two versions built from the same code:

- **Deft** (Google Play) leaves out what Play does not allow a launcher to have: text messages, phone calls and call history, notification and accessibility access, the keyboard, usage stats, device admin, tap to pay, reading all your photos, and location all the time.
- **Deft Full** (from [deft.fyi](https://deft.fyi)) has all of it. If you try to install an app that needs one of those on the Play version, Deft tells you so and points you to Deft Full.

## Why you'll like it

- **Make the app you actually want.** Tell the assistant what you need and watch it appear on your home screen. Ask for changes until it's right.
- **You decide what every app can touch.** Each app asks for exactly what it needs and tells you why. Say no and it doesn't get it. Change your mind later with one tap.
- **No surprises.** Nothing acts for an app without your OK. A dashboard shows what each app is allowed to do and keeps a log of everything it did.
- **Apps can't snoop on each other.** Every app lives in its own sealed space, apart from the others.
- **Still your Android phone.** Your regular apps are all there, in one searchable list with your web apps. Deft just gives you a home screen you can make your own, down to the colors.
- **Nothing to hack.** It's one ordinary app. No rooting, no custom software, no voided warranty.
- **Share what you build.** Host an app as a plain website, optionally signed, and share one link. Anyone with Deft can install it from that link.

## Learn more

- [Getting started](docs/GETTING_STARTED.md): put it on a phone or emulator.
- [How it works](docs/how-it-works.md): how apps are kept apart, how access is granted, and what Android doesn't allow.
- [Writing an app](docs/writing-apps.md): build apps by hand, with the full reference.

Contributing? `bun scripts/check.ts` runs every test and check; add `--device` to also run the tests on a connected phone (this can wipe the debug app's data).
