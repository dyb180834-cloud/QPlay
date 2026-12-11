# QPlay

[简体中文](README.md) · [Download](https://github.com/deku772/QPlay/releases) · [Issues](https://github.com/deku772/QPlay/issues)

**Mirror your phone onto the head unit — with a single app on the car side.**

QPlay is an open-source projection receiver that runs on **Android head units**. It brings together three links — CarLink (ICCOA), CarPlay and HiCar. (The Baidu CarLife mode was retired in 0.5.4, see below.) No phone-side installation, no browser runtime, no root.

- License: AGPL-3.0
- Head unit: Android 7.0+, both ABIs (arm64-v8a / armeabi-v7a)
- Current version: **0.6.7** (versionCode 89)

### What's new in 0.5.8

- **HiCar is the third connection mode**: its own home-screen tab, wireless through the car hotspot or a local hotspot (USB wired also wired up), with the pairing QR code and PIN embedded right in the home panel instead of a separate black-box page.
- **CarPlay can reuse the car hotspot**: when Connection setup is on "car hotspot", CarPlay no longer forces Wi-Fi Direct, so older head units without P2P still work.
- **Start / Disconnect stay visible** after switching tabs.
- **Projection follows the negotiated canvas**: portrait canvas stays portrait, landscape stays landscape, and a rotation restarts the session so the phone re-encodes for the new orientation.
- The reward QR code is now just the QR code.

---

## Why QPlay

**1. Use the car link the phone already has.**
Xiaomi CarWith, OPPO Car+ and vivo Jovi InCar live in the phone's system. QPlay just accepts the session on the head-unit side, so there is nothing to install on the phone.

**2. One app on the head unit.**
Browser-based approaches (for example OpenXPlay, which needs a browser runtime and one app on each side) require two installations. QPlay is a single APK: install, pick a mode, project.

**3. A restrained design language.**
The UI keeps Apple's simplicity, elegance and restraint: one screen with three protocols and two primary buttons (Start / Disconnect). No fake car desktop, no decorative animation — large targets, low visual noise, usable with a glance.

**4. Open source and auditable.**
AGPL-3.0. Protocol stacks, SDK compatibility fixes and crash reporting are all public; open an issue or fork it.

---

## Three links, one entry point

Switch between CarLink / CarPlay / HiCar on the home screen; choose wireless or USB.

| Link | Phone side | Transport | Status |
|------|------------|-----------|--------|
| **CarLink** (ICCOA) | Xiaomi CarWith, OPPO Car+, vivo Jovi InCar, … | Wi-Fi Direct / car hotspot / USB | Stable |
| **CarPlay** | iPhone | Wireless (Wi-Fi Direct + AirPlay + MFi / reuse car hotspot) / USB | Experimental, wireless handshake still being tuned |
| **HiCar** | Huawei / Honor phones | Wireless (car hotspot / local hotspot) / USB | Wireless validated on a Mate 60 Pro (HarmonyOS 4.2); USB experimental |

All three links are mutually exclusive: only one session may own USB / the radio at a time, and switching tears the previous link down first.

---

## Download & install

- **GitHub Releases**: https://github.com/deku772/QPlay/releases
- **Gitee mirror**: https://gitee.com/deku772/QPlay/releases
- A single APK; install it on the head unit. Upgrades install over the old build (same package id).
- If Android reports a signature mismatch, uninstall the old build first.
- In-app update only downloads and verifies the APK, then opens the system installer for you to confirm.

## Updates & feedback

- **GitHub (primary)**: source, [Releases](https://github.com/deku772/QPlay/releases) and [issues](https://github.com/deku772/QPlay/issues). The in-app feedback link points here too.
- **Gitee mirror (China)**: [gitee.com/deku772/QPlay](https://gitee.com/deku772/QPlay); the in-app update check reads this mirror’s releases.
- **WeChat**: follow the official account “轻消息” for release notes and compatibility progress.

## Connecting

### CarLink

1. Open QPlay on the head unit, choose **CarLink**, pick wireless or USB, tap **Start**.
2. Open the phone's built-in car link: Xiaomi CarWith / OPPO Car+ / vivo Jovi InCar.
3. Select this head unit from the list.

- Wireless prefers **Wi-Fi Direct**: turn the car hotspot off before connecting (they share the radio).
- OPPO Car+ supports Wi-Fi Direct only.
- The car-hotspot mode suits phones that join it automatically after pairing. You turn the hotspot on in the car's system settings; QPlay only passes the hotspot name/password to the phone. Enter both under Connection setup (saved on confirm). A mismatch shows "incorrect password" on the phone; leaving them empty means the phone cannot join automatically.
- USB is the most stable and lowest-latency path: plug in to connect, unplug to return to standby.

### CarLife (retired in 0.5.4)

The CarLife mode has been removed from the home screen; it could never match the CarLink experience:

- **Wireless can only be started from the phone.** OPPO Car+ / the Baidu CarLife component requires the user to walk through Settings → Car+ Connect → Wireless connect → CarLife → Connect. No broadcast from the head unit makes it appear automatically — that auto-discovery is a CarLink/ICCOA feature. The component also only resolves the head-unit IP in a hotspot topology (phone hotspot with the head unit joining it, or head-unit hotspot joined by the phone); a plain shared LAN does not work.
- **USB (AOA)** establishes the session and the picture, but audio playback is silent on real devices and is not fixed yet.

So 0.5.4 focuses on CarLink and CarPlay; HiCar joined as the third link in 0.5.6–0.5.8. The CarLife code and layout are still in the repository; restoring the entry only needs `mode_carlife` switched back to `visible`. Historical notes: [docs/CarLife连接说明.md](docs/CarLife连接说明.md) (Chinese).

### CarPlay (experimental)

- Choose **CarPlay**; the iPhone must be Bluetooth-paired first (and be the only paired iPhone).
- Wireless prefers Wi-Fi P2P + AirPlay; if Connection setup is on **car hotspot**, CarPlay reuses the hotspot that is already running on the head unit instead of building P2P (name/password from Connection setup).
- Wired uses USB (IAP2 / NCM).
- The wireless session is still torn down by some iPhones during AirPlay setup; the wired path is implemented but not yet validated on device.

### HiCar (experimental; wireless validated on device)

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

- Three modes (CarLink / CarPlay / HiCar) on one screen; the CarLife mode was retired in 0.5.4.
- Wireless (Wi-Fi Direct / car hotspot / local hotspot) and USB.
- HiCar QR code and PIN embedded in the home panel; car hotspot, band and head-unit Bluetooth address live under Settings → HiCar and persist.
- CarPlay can reuse the car hotspot, so older head units without Wi-Fi Direct can still connect an iPhone.
- 2K / 1080p and 30 / 60 fps quick toggles.
- Reverse touch (UIBC), steering-wheel key forwarding, audio playback with a jitter buffer.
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
| `source/` | Android head-unit app (Kotlin + some Java) |
| `docs/` | Compatibility notes, protocol write-ups, design evaluations |
| `releases/` | SHA-256 of each APK |
| `marketing/` | Release artwork |
| `decompiled-sdk/` | Decompiled SDK reference (research only) |
| `tools/` | Release and self-check scripts |

---

## Roadmap

- CarPlay wireless + wired working on real hardware.
- HiCar USB wired validation and stability work.
- Minimal phone-side companion app for Android phones without a native car link.
- More head-unit models and low-end performance work.

## License & credits

Released under **AGPL-3.0** — see [LICENSE](LICENSE). Bundled GPL-3.0 components are described in [CARPLAY-STACK-NOTICE.txt](source/app/src/main/assets/CARPLAY-STACK-NOTICE.txt).

Open-source projects this work builds on:

- Headunit Revived (andrerinas) — the upstream this fork grew from
- wheelplay (fython, GPL-3.0) — CarPlay / AirPlay stack
- DiPlay, xcertplay 5415 — CarPlay / MFi references
- BYDMate (AndyShaman) — BYD HUD reference

SDKs and libraries: ICCOA CarLink SDK (Xiaomi CarWith), Baidu CarLife SDK, BouncyCastle, jMDNS, EasyLogger, AndroidX and Material Components.

CarPlay is provided by an open-source implementation and **does not use Apple MFi certified hardware**; use at your own risk. SDK copyrights remain with their vendors.

## Donation wall

If QPlay helped you, you can support it from the About screen. Every donor's name will be engraved here:

<!-- Donations: append as - name (date) -->
- 姜健 (2026-12-09)
