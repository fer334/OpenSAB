<p align="center">
  <img src="fastlane/metadata/android/en-US/images/icon.png" width="96" alt="OpenSAB" />
</p>

<h1 align="center">OpenSAB</h1>

<p align="center">
  <strong>Free, open-source Android app for Honda motorcycles with Bluetooth.</strong><br />
  Music, turn-by-turn guidance, calls, messages, local ride logging, offline AI, crash alerts and garage webhooks — controlled from your handlebar.<br />
  No account. No cloud. No ads.
</p>

<p align="center">
  <a href="https://github.com/subenoeva/OpenSAB/releases/latest">
    <img src="https://img.shields.io/github/v/release/subenoeva/OpenSAB?style=flat-square&color=38bdf8" alt="Latest release" />
  </a>
  <a href="https://github.com/subenoeva/OpenSAB/releases">
    <img src="https://img.shields.io/github/downloads/subenoeva/OpenSAB/total?style=flat-square&color=34d399" alt="Downloads" />
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(arm64)-3ddc84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+ arm64" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL--3.0--or--later-60a5fa?style=flat-square" alt="License: GPL-3.0-or-later" />
  </a>
</p>

<p align="center">
  <a href="https://github.com/subenoeva/OpenSAB/releases/latest"><strong>Download APK</strong></a> ·
  <a href="../../wiki/Installing">Setup Guide</a> ·
  <a href="../../wiki/Compatible-Bikes">Compatible Bikes</a> ·
  <a href="../../issues/new/choose">Report Your Bike</a>
</p>

---

## See it in action

https://github.com/user-attachments/assets/05c0f760-1647-4e0a-9d28-3db2125d65d1

<sub>The cockpit section is a simulation of the 2024+ CB650R 5" TFT and left 4-way switch to show how handlebar controls respond; the phone clips are live screen recordings from the app.</sub>

---

## What you get on the dash

Controlled from your left handlebar switch, with voice and sound cues through your helmet headset so you do not have to look down:

| Feature | What it does |
|---|---|
| **Music** | Shows the current track, play/pause, skip and handlebar volume for any Android media player (Spotify, Tidal, YouTube Music, podcasts...). Optional auto-start on connect and auto-pause on disconnect |
| **Navigation** | Turn arrows and distances from **Google Maps**, **Organic Maps**, and **CoMaps** on the dash. Voice destination search launches **Google Maps**. *(The bike's cluster itself only displays turn prompts, not a full map)* |
| **Calls** | Caller ID on the dash with answer and decline from the handlebar; call starred contacts or dial by voice |
| **Messages** | WhatsApp, Telegram, Signal and SMS shown on the dash and read aloud in your helmet; reply by voice or with quick replies |
| **Weather** | Current conditions and the next few hours from Open-Meteo |
| **Garage & safety prompts** | One-press proximity prompt on the dash to trigger a garage door webhook, plus a cancellable SOS countdown if a crash is detected |

## What you get on your phone

- **Live cluster mirror** — see and operate what the motorcycle screen is showing right on your phone.
- **Local ride log** — records every ride automatically while connected to the bike, with dark 3D terrain relief and satellite maps, elevation, curves, estimated max lean angle, per-kilometre splits, **3D route replay**, shareable route postcards, privacy zones (to hide home/work) and **GPX / GeoJSON / CSV** export. Everything stays on your phone unless you export it.
- **Optional offline AI (OpenSAB Assist)** — a compact 0.5B model that runs 100% locally on supported `arm64` phones to summarize long incoming messages in your helmet, suggest contextual quick replies on the dash and write ride summaries. Unloads from RAM when the bike disconnects.
- **Optional crash detection (eCall)** — watches your phone's accelerometer while riding, starts a cancellable SOS countdown on the dash after a heavy impact and sends an emergency SMS with your GPS location (includes a safe test mode that sends no SMS).
- **Optional garage & webhooks** — proximity prompts on the dash to open your garage door or trigger Home Assistant / HTTPS webhooks, with tokens stored securely in Android Keystore.
- **Built-in app updater** — checks official GitHub Releases inside the app (never while riding), verifies the downloaded APK against SHA-256 and launches the Android installer directly.

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="23%" alt="3D terrain ride map" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="23%" alt="Ride curves and lean angle" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="23%" alt="Offline local AI settings" />
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="23%" alt="Settings hub and built-in updater" />
</p>

---

## Will it work with my bike?

OpenSAB is ridden daily on a **2024 Honda CB650R** (5" colour TFT) with a Google Pixel 7. Other Honda motorcycles with the same Bluetooth unit (CBR650R, CB750 Hornet, XL750 Transalp, NX500, Forza, X-ADV and others that work with Honda's app) should work too — when you pair a new bike, OpenSAB asks whether your dash is **colour TFT** or **segment LCD** and adapts to it.

**Requirements (original app):**
- **Android 8.0 or newer**, 64-bit (`arm64-v8a`), with Bluetooth. The original project is Android-only. This fork has a separate experimental [iOS 18+ companion port and feature matrix](ios/README.md); hardware projection and Android parity are not established.
- **Google Maps**, **Organic Maps**, or **CoMaps** for turn-by-turn guidance. Starting a route by destination requires **Google Maps**.

Tried it on your bike? A quick [compatibility report](../../issues/new/choose) helps a lot, even if it just works. See the [Compatible Bikes](../../wiki/Compatible-Bikes) list in the wiki.

---

## Installing

> [!IMPORTANT]
> **Coming from Honda's app?** Uninstall it and forget the bike in Android's Bluetooth settings before pairing with OpenSAB, or the bike will refuse to pair.

1. Open [GitHub Releases](https://github.com/subenoeva/OpenSAB/releases/latest) on your phone and download the latest signed `.apk` (each release includes its `.sha256` checksum).
2. Tap the downloaded `.apk` to install OpenSAB (Android will ask you to allow installing apps from your browser or file manager once).
3. Open the app, grant only the permissions you want and pair your bike. Step-by-step guides with screenshots: [Installing](../../wiki/Installing) and [Pairing Your Bike](../../wiki/Pairing-Your-Bike).

Once installed, OpenSAB checks for new official releases automatically when you open the app (never while connected to the motorcycle) and installs verified updates directly from **Settings › App updates**.

---

## Privacy & your data

- **No account, no cloud, no analytics, no ads.** Google Play Services are not required.
- **Strict minimal network access.** OpenSAB only talks to the internet for:
  1. Weather forecasts from Open-Meteo for your approximate location (plus Android's geocoder for the town name).
  2. Map tiles only when you open a ride map (OpenFreeMap streets, or IGN PNOA / EOX satellite if selected). Recording a ride downloads nothing.
  3. Optional GitHub Releases update checks (never while riding; can be turned off in Settings).
  4. Optional one-time download of the offline OpenSAB Assist AI model, if you enable it.
  5. Optional garage webhooks you configure yourself.
- **Your rides stay on your phone** unless you choose to export them.
- **Only Bluetooth is required.** Every other permission unlocks one specific feature, and the app keeps working without the rest. See [Permissions](../../wiki/Permissions) for the exact breakdown.

---

## Help & community

- **Something not working?** Check [Troubleshooting](../../wiki/Troubleshooting) and the [FAQ](../../wiki/FAQ), or [open an issue](../../issues/new/choose).
- **How do I navigate from the handlebar?** Read [Using The Cluster](../../wiki/Using-The-Cluster).
- **Questions, ideas & feedback:** join [Discussions](../../discussions).
- **Using another navigation or music app?** [Open an app support request](../../issues/new?template=app_support_request.yml).
- **Testing on another Honda?** A [compatibility report](../../issues/new/choose) helps even when everything works. If something fails, a session log from one connection helps fix it — [Contributing Traces](../../wiki/Contributing-Traces) explains how to export one cleanly.

Developers will find the architecture, build instructions and full Bluetooth protocol documentation in the [wiki](../../wiki).

---

## Legal & License

OpenSAB is an independent project and is not affiliated with, endorsed by or supported by Honda Motor Co., Ltd. "Honda" and model names are trademarks of their owners and are used here only to describe compatibility. The protocol was documented for the sole purpose of interoperability and the app contains no third-party proprietary code. Use it at your own risk and never interact with your phone while riding.

Copyright (C) 2026 The OpenSAB contributors — licensed under the [GNU General Public License v3.0 or later](LICENSE).
