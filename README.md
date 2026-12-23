![MyClip cover art](.github/readme/cover.png)

# MyClip

Copy on your phone and paste on your Mac, or the other way around. MyClip syncs text and images between Android and macOS directly over Tailscale. There is no account and no server in the middle.

![MyClip screenshots](.github/readme/screenshots.png)

## How it works

- The Mac app sits in the menu bar. It listens only on the Mac's Tailscale address, at port 3029, and passes clips between the Mac and every paired phone. Tailscale encrypts the traffic.
- The Android app is built with Expo. A Kotlin module keeps one WebSocket open to the Mac and reads and writes the clipboard.
- Either app can switch any device on or off, including the other one. A device that is off neither sends nor receives. A phone can always switch itself, even offline. Switching other devices needs a connection to the Mac.
- The newest copy wins. Each clip carries its age instead of a time, so an old phone copy can't replace a newer Mac copy, even if the two clocks disagree.
- A copy made offline is sent when the phone reconnects, unless something newer was copied meanwhile. Only the latest clip waits to be sent, and only in memory.

Each clip can be up to 15 MB. Larger images are compressed to JPEG. Text is synced without formatting. Files don't sync, except a single image copied in Finder.

Copies that a password manager marks as sensitive stay on the device where they were made.

One-time codes that arrive on the phone are copied and synced by themselves, even while it is locked. Screenshots taken on the phone are sent to the Mac by themselves too.

## Set up

You need Tailscale on both devices, plus Xcode, Node 24, JDK 17 and the Android SDK to build. Run from the project root.

```sh
mac/build.sh
```

This installs MyClip in /Applications and opens it at login. It signs with your Apple Development certificate if there is one. If you have several, put `SIGN_IDENTITY=<hash>` in `mac/signing.local`.

Then build the Android app for an ARM64 phone and install it over USB. MyClip needs Android 10 or newer.

```sh
cd mobile
npm ci
npx expo prebuild --platform android --no-install
cd android
NODE_ENV=production ./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

The release build uses a debug signing key. Use your own signing configuration for distribution. Expo Go can't run the app because of the Kotlin module.

To pair, choose **Pair a Phone** in the Mac menu bar and open MyClip on the phone. Tap **Pair** when both show the same number. Or tap **Scan code instead** and scan the QR code.

The Mac asks Tailscale for its devices and offers to pair with Android devices that are online and signed in to the same account. This needs the Tailscale app or its command line tool on the Mac. The phone listens for offers, on port 3030 of its Tailscale address, only while MyClip is open and unpaired. An offer can't tell which app on the phone receives it, so use the QR code if you don't trust an app installed there.

An offer or code works once and expires after ten minutes. Each phone gets its own token, and removing a phone on the Mac revokes it.

Turn off other clipboard sync apps first, so two apps aren't updating the same clipboard.

### Accessibility permission

Android hides the clipboard from background apps. To send what you copy in other apps, turn on MyClip under **Settings → Accessibility → Installed apps**. If Android says the setting is restricted, open MyClip's App info, tap ⋮ and choose **Allow restricted settings**.

The service watches for Android's clipboard preview, a copied message or a copy button. It then shows an invisible one-pixel window for a moment, because only the app with focus may read the clipboard. Unlike opening an activity, this leaves the keyboard and fullscreen video alone. Nothing else on the screen is stored or sent.

Without the permission, the phone still receives clips, and sends the clipboard whenever you open MyClip.

### One-time codes

MyClip copies sign-in codes from texts, emails and chat messages. Turn this on or off with **One-time codes** in the Android app, which also asks for what it needs:

- **Allow texts** reads each text as it arrives, without waiting for the messaging app.
- **Allow notifications** finds codes in email and chat notifications, including RCS chats.
- **Allow while locked** exempts MyClip from battery optimization, so a code reaches the Mac while the phone sleeps.

Messages are checked on the phone. Only the code is copied and sent. A code is 4 to 8 digits, or a short mix of letters and digits, near a word such as "code" or "verification". Each code is copied once, even when a text also shows a notification.

When a code reaches the Mac, a small popover appears under the menu bar icon for five seconds. Hover over it to see the code, or click it to close it.

<img src=".github/readme/popover.png" width="596" alt="The popover with the code hidden, and with the code showing while the pointer is over it">

Android 15 and newer can hide notifications that contain a code from other apps. Texts aren't affected. To let MyClip read codes from email and chats, run this once with the phone connected:

```sh
adb shell cmd appops set com.kalenwallin.myclip RECEIVE_SENSITIVE_NOTIFICATIONS allow
```

Use `default` instead of `allow` to undo it. You need to run it again if you uninstall the app.

### Screenshots

A screenshot taken on the phone goes straight to the Mac's clipboard, ready to paste. What you copied on the phone stays on its clipboard. Turn this on or off with **Screenshots** in the Android app.

**Allow photos** lets MyClip see new files in the Screenshots folder. Choose **Allow all**, because Android leaves new screenshots out of a limited selection. MyClip only opens images saved in that folder in the last minute.

Screenshots taken on the Mac sync when they are copied to the clipboard, for example with Control-Shift-Command-4. Ones that are only saved as files stay on the Mac.

### History

The Android app keeps what it sent and received, so you can copy it again. Tap **History** to see it, and tap an item to copy it and sync it. The Mac app has no history.

- It keeps up to 100 items for 7 days, and up to 200 MB. Copying the same thing again moves it to the top.
- One-time codes aren't saved, and neither is anything a password manager marks as sensitive. Other passwords you copy are, until you delete them.
- It is encrypted with a key from Android's key store and stays on the phone. Turning history off deletes it.
- It only has what reached the phone. If you copy several things on the Mac while the phone is disconnected, only the last one arrives.

### Limits

- An app that copies without a preview, message or button labeled Copy can be missed. Open MyClip to send it.
- Android can show "pasted from your clipboard" when MyClip reads a copy. You can turn this off in Android's privacy settings.
- One Mac acts as the hub, so phones can't sync with each other while it is asleep.

## Development

The hub tests run the built Mac app on a private pasteboard and connect simulated phones to it.

```sh
mac/build.sh --no-install
node --test test/hub.test.mjs
(cd mobile && npm run check)
(cd mobile/android && ./gradlew :clip:testDebugUnitTest)
```

The last one checks which messages count as a one-time code.

After changing `mobile/logo.svg`, run `mobile/render-icons.sh`.

MyClip replaces my use of [ClipSync](https://github.com/WinShell-Bhanu/Clipsync), which gave me the idea of using an accessibility service. It shares no code with it.
