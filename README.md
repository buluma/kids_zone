<div align="center">

# 🧸 Kids Zone

**An Android launcher that gives kids their own space, and gives parents the PIN.**

[![Android](https://github.com/buluma/kids_zone/actions/workflows/android.yml/badge.svg?branch=master)](https://github.com/buluma/kids_zone/actions/workflows/android.yml)
[![Server](https://github.com/buluma/kids_zone/actions/workflows/server.yml/badge.svg?branch=master)](https://github.com/buluma/kids_zone/actions/workflows/server.yml)
![Android 11+](https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white)
![Works offline](https://img.shields.io/badge/works-offline-8A63D2)

[Features](#-features) · [How it works](#-how-it-works) · [Protection modes](#-protection-modes) · [Build](#-build) · [Family server](#-family-server)

</div>

> [!WARNING]
> This is a development build. Keep a parent present until the managed release checks pass on dedicated hardware.

## ✨ Features

| | |
|---|---|
| 👧 **Child profiles** | Each child gets their own Home, approved apps and optional PIN |
| ⏱️ **Timed sessions** | Set a length or an end time, up to 12 hours, with a one-minute warning |
| 🌙 **Weekly times** | Bedtime, school or anything else, with the apps allowed during each |
| ⏳ **Daily limits** | Cap all screen time, a category or a single app for each weekday |
| 🎉 **Special dates** | Relax the usual week for holidays and days off |
| 🎁 **Extra time** | Add time for today with the parent PIN |
| 🤖 **Automatic start** | Sessions that start and end on schedule, on managed devices |
| 📊 **App time and history** | See what was used, what was blocked and when, with trends over 7 or 30 days |
| 🔐 **Encrypted export** | Back up profiles behind a passphrase and restore them elsewhere |

## 🔄 How it works

```mermaid
flowchart LR
    P([🔑 Parent PIN<br/>or biometrics]) --> S[Start session]
    S --> H[🧸 Child's Home]
    H --> R{Allowed by<br/>rules and limits?}
    R -- Yes --> A[▶️ App opens]
    R -- No --> C[🚫 Closed, with the reason]
    A --> T[⏰ Time is up]
    T --> X([🔑 Parent exit])
```

## 🔒 Protection modes

| Mode | What it does | What can still get out |
|---|---|---|
| **Supervised** | Controls this launcher only | Home, Recents, notifications, links and split screen |
| **Screen pinning** | Blocks normal Home and Recents for one Android task | Android's own unpin gesture, and links inside the pinned task |
| **Shared device** | Covers unapproved apps and brings the child's screen back | Brief access before it reacts, system panels and split screen |
| **Managed** | Android itself enforces the approved apps | Strongest option, but it needs device ownership and is still being validated |

Shared device needs **Usage access** and **Appear on top**. Daily limits and app time need **Usage access**. Check emergency calling on the device before you rely on it.

## 🔨 Build

You need JDK 17, Android SDK 36, Build Tools 35.0.0 and NDK 28.2.13676358, with `ANDROID_HOME` set to the SDK.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

The debug APK lands in `app/build/outputs/apk/debug/`.

<details>
<summary><b>📱 Device tests</b></summary>

<br/>

Use a disposable Android 15 AOSP emulator with Clock and Calendar and a clean Kids Zone installation. Never run these against a family's data. Install both debug APKs, then run:

```sh
adb -s "$EMULATOR_SERIAL" shell am instrument -w space.opsio.kidszone.test/androidx.test.runner.AndroidJUnitRunner
```

</details>

<details>
<summary><b>🤖 Managed emulator</b></summary>

<br/>

**⚠️ Never provision a personal phone.** If Kids Zone breaks during a managed session, recovery can require a factory reset.

`ManagedSessionTest` runs only where Kids Zone is device owner and is skipped elsewhere. Use a fresh disposable AVD with no accounts and no existing owner. Install Kids Zone, make it the owner, then restart it:

```sh
adb -s "$EMULATOR_SERIAL" shell dpm set-device-owner space.opsio.kidszone/.Owner
```

Parent exit does not remove device ownership, so discard the AVD afterwards.

</details>

## 📡 Family server

Kids Zone works without a server. If you want reports in a browser, run the optional one in [`server/`](server/README.md) and pair devices with it over HTTPS.

- An unpaired device sends nothing.
- A paired device sends profiles, installed app names, app time, extra time, device details and history. It never sends PINs or wallpapers.
- Nothing the server answers can change a rule, a session or the lock.

## 🗂️ Project layout

| Path | Contents |
|---|---|
| [`app/`](app) | The Android launcher |
| [`server/`](server) | The optional family server and its reports page |
| [`contract/`](contract) | Example messages that the tests of both sides read |
