# QPlay

[简体中文](README.md) · [Download](https://github.com/deku772/QPlay/releases) · [Issues](https://github.com/deku772/QPlay/issues)

**Mirror your phone onto the head unit — with a single app on the car side.**

QPlay is an open-source projection receiver that runs on **Android head units**. It brings the phone's native car-connectivity — CarLink (ICCOA), CarLife, HiCar and CarPlay — to the car display. No phone-side installation, no replacement ecosystem, no browser runtime, no root. CarLife offers both USB wired and wireless transport; see below.

- License: AGPL-3.0
- Head unit: Android 7.0+, both ABIs (arm64-v8a / armeabi-v7a)
- Current version: **0.8.12** (versionCode 124)

---

## Philosophy: elegant, restrained, minimal

QPlay starts from a simple idea: the head unit should be the screen, not another ecosystem. We do not build a second car OS or ask users to rebuild their digital life in the car.

- **Native first.** Use the car connectivity already built into the phone: Xiaomi CarWith, OPPO Car+, vivo Jovi InCar, Apple CarPlay, Huawei HiCar. Nothing extra to install on the phone; QPlay only accepts the native session on the head-unit side.
- **One phone is enough.** Apps, accounts, navigation, music and voice stay on the phone. Plug in on the road and the car shows the large-screen phone experience you already know; unplug and take it with you, with no data to migrate between systems.
- **No extra burden on the car.** If one USB cable can do the job, we do not ask the head unit to run an extra hotspot, join a network or spend car data. No root, no flashing, no browser runtime — keep the dependencies to a minimum.
- **Restrained by design.** Low visual density, few layers, large touch targets; no fake car desktop and no decorative animation. Let the software handle the routine: start and connect automatically whenever possible, and recover gracefully after interruptions.
- **Open and auditable.** AGPL-3.0, with public protocol stacks, compatibility fixes and diagnostic records: inspect it, improve it, build on it.
- **One protocol at a time.** The start screen is the protocol picker: the current order is CarLink, CarLife, HiCar and CarPlay. Each new native car link gets one equally clear tab, added only after validation on real hardware. We grow one by one instead of piling up features that interfere with each other.

We are not chasing “more features”. The goal is to bring the phone's native large-screen experience to the car — quietly, reliably, and with as little in the way as possible.

---

## Four links, one entry point

The home-screen order is **CarLink / CarLife / HiCar / CarPlay**, with only the transport options relevant to the selected link.

| Link | Phone side | Transport | Status |
|------|------------|-----------|--------|
| **CarLink** (ICCOA) | Xiaomi CarWith, OPPO Car+, vivo Jovi InCar, … | Wi-Fi Direct / car hotspot / USB | Stable |
| **CarLife** | Baidu CarLife+, OPPO Car+, … | USB wired (AOA); wireless on the same Wi-Fi (since 0.8.6) | Wired verified on a real car (2026-12-18): video, audio, touch and steering-wheel keys all work. Wireless entry open, pending on-car validation |
| **HiCar** | Huawei / Honor phones | Wireless (car hotspot / local hotspot) / USB | Stable (wireless validated on a Mate 60 Pro, HarmonyOS 4.2) |
| **CarPlay** | iPhone | Wireless (Wi-Fi Direct + AirPlay + MFi / reuse car hotspot) / USB | Stable |

All four links are mutually exclusive: only one session may own USB / the radio at a time, and switching tears the previous link down first.

---

## Download & install

- **GitHub Releases**: https://github.com/deku772/QPlay/releases
- **Gitee mirror**: https://gitee.com/deku772/QPlay/releases
- **Project homepage**: https://deku772.github.io/QPlay (English: /en.html)
- A single APK; install it on the head unit. Upgrades install over the old build (same package id).
- If Android reports a signature mismatch, uninstall the old build first.
- In-app update only downloads and verifies the APK, then opens the system installer for you to confirm.

## Compliance

- QPlay is for **research, learning and development** only; it is not distributed for commercial in-car use and comes with no warranty of any kind.
- **Any safety or legal consequences of using QPlay in a real vehicle are the user's own responsibility.** Using a phone projection while driving violates road-traffic safety law; use it only in safe scenarios such as parked cars or front-seat demos.
- CarPlay is provided by an open-source implementation and **does not use Apple MFi-certified hardware**; SDKs and protocols remain the property of their respective vendors.

## License & derivative works

QPlay is released under **AGPL-3.0**. Derivatives must keep the license, keep attribution (QPlay and upstream Headunit Revived), and provide complete source code to all users. Closed-source rebrands violate the license; we will first ask for compliance, then file GitHub DMCA takedowns and app-store complaints. Full policy: [LICENSE-COMPLIANCE.md](LICENSE-COMPLIANCE.md).

## Updates & feedback

- **GitHub (primary)**: source, [Releases](https://github.com/deku772/QPlay/releases) and [issues](https://github.com/deku772/QPlay/issues). The in-app feedback link points here too.
- **Gitee mirror (China)**: [gitee.com/deku772/QPlay](https://gitee.com/deku772/QPlay); the in-app update check reads this mirror’s releases.
- **WeChat**: follow the official account “轻消息” for release notes and compatibility progress.
- **QQ group**: 1135896563 — release notes, compatibility progress and discussion.
- **QQ group**: 1135896563 — release notes, compatibility progress and discussion.

## Connecting

### CarLink

1. Open QPlay on the head unit, choose **CarLink**, pick wireless or USB, tap **Start**.
2. Open the phone's built-in car link: Xiaomi CarWith / OPPO Car+ / vivo Jovi InCar.
3. Select this head unit from the list.

- Wireless prefers **Wi-Fi Direct**: turn the car hotspot off before connecting (they share the radio).
- OPPO Car+ supports Wi-Fi Direct only.
- The car-hotspot mode suits phones that join it automatically after pairing. You turn the hotspot on in the car's system settings; QPlay only passes the hotspot name/password to the phone. Enter both under Connection setup (saved on confirm). A mismatch shows "incorrect password" on the phone; leaving them empty means the phone cannot join automatically.
- USB is the most stable and lowest-latency path: plug in to connect, unplug to return to standby.

### CarLife (wired verified on car; wireless since 0.8.6)

- The entry sits next to CarLink. A small wireless/wired toggle lives under its tab (stored separately from CarLink's transport preference; wired is the default).
- **USB wired**: plugging in auto-connects and enters projection, unplugging disconnects back to the home screen. Video, audio (music / TTS / voice assistant channels) and reverse touch are verified on a real car; steering-wheel track skip and play/pause work inside the projection page.
- **Wireless**: the phone and the head unit must share a LAN (the car joins the phone hotspot, or vice versa). The home screen keeps UDP 7999/8999 discovery and /24 scanning running, so opening CarLife / Car+ on the phone connects automatically. Opened in 0.8.6, pending on-car validation.
- Steering-wheel keys are sent as CarLife 0x68008 protocol codes, with the play direction driven by the phone-reported 0x10026 music state and an idempotent resend as fallback.
- The shared USB path now waits for permission, restarts scanning after approval, resets state on unplug and keeps protocols isolated. With USB plug auto-launch disabled, background plugging no longer triggers a permission dialog; this has been verified on the Redmi test device.

Usage and acceptance checklist: [docs/CarLife连接说明.md](docs/CarLife连接说明.md) (Chinese).

### CarPlay

- Choose **CarPlay**; the iPhone must be Bluetooth-paired first (and be the only paired iPhone).
- Wireless prefers Wi-Fi P2P + AirPlay; if Connection setup is on **car hotspot**, CarPlay reuses the hotspot that is already running on the head unit instead of building P2P (name/password from Connection setup).
- Wired uses USB (IAP2 / NCM).
- Both wireless and USB wired are validated on real hardware.

### HiCar

1. Pair the phone with the head unit over Bluetooth first — without it, HiCar rejects the handshake.
2. Open QPlay, switch to **HiCar**; for wireless choose **car hotspot** or the local hotspot (car hotspot is the default).
3. Tap **Start**, then scan the QR code shown in the home panel with HiCar, or type the 6-digit PIN.
4. After phone-side authentication the projection goes full screen; touch, steering-wheel keys and rotation all reuse the same projection surface as CarLink.

- **Car hotspot** mode: turn the hotspot on in the car's settings first; its name/password must match what you entered under Connection setup → car hotspot. QPlay only passes the credentials to the phone.
- **Local hotspot** mode: QPlay asks the head unit to start a local hotspot (Android 8.0+), so no hotspot is needed beforehand.
- Tested on a Redmi K20 Pro head unit + Huawei Mate 60 Pro (HarmonyOS 4.2.0.223); USB wired is wired up but not yet validated on device.

---

## Head-unit compatibility

QPlay aims at "any Android 7.0+ head unit, one APK, no root, no custom firmware, no dongle". It also works around common low-end head-unit defects:

- Bluetooth chips without extended advertising: a traditional advertising frame is sent in parallel so the phone can still discover the car.
- Hotspot APIs unavailable to normal apps: the app advertises Wi-Fi P2P only.
- Laggy touch: gestures are captured and locked, coordinates are corrected against the real Surface pixels.
- Crash reports show the app version and the full stack trace.
- 32-bit and old-Android compatibility: Android 7.0–14 tested, arm64-v8a + armeabi-v7a.

Using an Android phone or tablet as the head unit works the same way. **A minimal phone-side companion app is planned** for Android phones without a built-in car link.

---

## Features

- Four modes (CarLink / CarLife / HiCar / CarPlay) on one screen; CarLife offers wireless on the same Wi-Fi and USB wired.
- Wireless (Wi-Fi Direct / car hotspot / local hotspot) and USB.
- HiCar QR code and PIN embedded in the home panel; car hotspot, band and head-unit Bluetooth address live under Settings → HiCar and persist.
- CarPlay can reuse the car hotspot, so older head units without Wi-Fi Direct can still connect an iPhone.
- 2K / 1080p and 30 / 60 fps quick toggles.
- Reverse touch (UIBC), steering-wheel key forwarding, audio playback with a jitter buffer; for CAN-based steering wheels (e.g. Chery "wecarflow" ROMs) a CAN bridge forwards keys even when the system consumes them before Android.
- Car hotspot and Wi-Fi Direct are strictly exclusive: AP mode never issues any Wi-Fi Direct action.
- Rotation follows the negotiated canvas: portrait stays portrait, landscape stays landscape, no stretching; rotating restarts the session so the phone re-encodes.
- Auto pairing code, re-advertise watchdog, session arbitration, AOA residue hint.
- Head-unit IP:5555 shown on screen for `adb connect`.
- Built-in hotspot tool, voice-engine power saving, root-channel toggle (LAN port 23 stays blocked).
- Bilingual UI, in-app update check.

---

## Build

JDK 21 and the Android SDK are required:

```bash
cd source
./gradlew assembleGithubDebug
./gradlew assembleGithubRelease
```

Outputs land in `source/app/build/outputs/apk/github/{debug,release}/`.

## Layout

| Path | Contents |
|------|----------|
| `index.html` | Project homepage (GitHub Pages) |
| `source/` | Android head-unit app (Kotlin + some Java) |
| `docs/` | Compatibility notes, protocol write-ups, design evaluations |
| `releases/` | SHA-256 of each APK |
| `marketing/` | Release artwork |
| `decompiled-sdk/` | Decompiled SDK reference (research only) |
| `tools/` | Release and self-check scripts |

---

## Roadmap

- More CarLife wired vehicle compatibility; on-car validation and reconnect hardening for CarLife wireless.
- HiCar USB wired validation and stability work.
- Minimal phone-side companion app for Android phones without a native car link.
- More head-unit models and low-end performance work.

## License & credits

Released under **AGPL-3.0** — see [LICENSE](LICENSE). Bundled GPL-3.0 components are described in [CARPLAY-STACK-NOTICE.txt](source/app/src/main/assets/CARPLAY-STACK-NOTICE.txt).

Open-source projects this work builds on:

- Headunit Revived (andrerinas) — the upstream this fork grew from
- wheelplay (fython, GPL-3.0) — CarPlay / AirPlay stack
- CarOne (taksssss, GPL-3.0) — CarLife+ protocol reference and partial implementation source
- DiPlay, xcertplay 5415 — CarPlay / MFi references
- BYDMate (AndyShaman) — BYD HUD reference

SDKs and libraries: ICCOA CarLink SDK (Xiaomi CarWith), Baidu CarLife SDK, BouncyCastle, jMDNS, EasyLogger, AndroidX and Material Components.

CarPlay is provided by an open-source implementation and **does not use Apple MFi certified hardware**; use at your own risk. SDK copyrights remain with their vendors.

## Donation wall

If QPlay helped you, you can support it from the About screen. Every donor's name will be engraved here:

<!-- Donations: append as - name (date) -->
- 姜健 (2026-12-09)
- 深蓝 (2026-12-18, 30 元)

> AI生成
