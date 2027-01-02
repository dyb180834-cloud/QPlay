<!--
  Maintenance policy: README.md / README.en.md are a showcase only, updated when a link's
  status changes significantly or the showcase screenshot changes. Do not edit them for
  routine releases or default changes; see Releases and the in-app "About" page for versions.
-->

# QPlay

[简体中文](README.md) · [Download](https://github.com/deku772/QPlay/releases) · [Changelog](CHANGELOG.md) · [Contributing](CONTRIBUTING.md) · [Issues](https://github.com/deku772/QPlay/issues)

**Mirror your phone onto the head unit — with a single app on the car side.**

QPlay is an open-source projection receiver that runs on **Android head units**. It brings the phone's native car-connectivity — CarLink (ICCOA), CarLife, HiCar and CarPlay — to the car display. No phone-side installation, no replacement ecosystem, no browser runtime, no root. CarLife offers both USB wired and wireless transport; see below.

![QPlay home screen: dark-blue bento card UI](marketing/images/qplay-home.png)

![Android 6.0+](https://img.shields.io/badge/Android-6.0%2B-3DDC84?style=flat-square) ![AGPL-3.0](https://img.shields.io/badge/license-AGPL--3.0-blue?style=flat-square) ![CarLink](https://img.shields.io/badge/CarLink-ICCOA-orange?style=flat-square) ![CarLife](https://img.shields.io/badge/CarLife-Baidu-red?style=flat-square) ![HiCar](https://img.shields.io/badge/HiCar-HarmonyOS-blue?style=flat-square) ![CarPlay](https://img.shields.io/badge/CarPlay-Apple-lightgrey?style=flat-square)

- License: AGPL-3.0
- Head unit: Android 6.0+ fully functional; Android 5.x installs and supports BLE discovery (via the `__register_atfork` shim), but the ICCOA handshake is limited by the SDK native layer (Midrive M04 fails init silently in testing); dual ABI (arm64-v8a / armeabi-v7a)

[Download](#download--install) · [Quick start](#quick-start) · [FAQ](#faq) · [Docs & updates](#docs--updates) · [Feedback](#updates--feedback)

---

## Screenshots

| Picture & link settings (full-width buttons + 5-step DPI) | About page (scan-to-download + vertical donor wall) |
| :---: | :---: |
| ![QPlay picture and link settings](marketing/images/qplay-carlink.png) | ![QPlay about page with download QR codes and donor wall](marketing/images/qplay-about.png) |

- **Dark blue by default**: deep blue-black surfaces with vivid brand-blue primary buttons and segmented controls; four mode cards on the left, status / settings / quick actions in the center, step-by-step guide on the right. Portrait head units fall back to a single column.
- **Tap-to-zoom donation QR**: the left column embeds the WeChat donation code; tapping opens a large centered version for easy phone scanning.
- **Full gallery**: see the latest [GitHub Release](https://github.com/deku772/QPlay/releases/latest) page for screenshots of every mode and settings page (screenshots show the Simplified Chinese UI).

---

## Quick start

Find your goal in the table, then follow the detailed steps:

| I want to… | Pick on the head unit | Success looks like | Details |
|------------|-----------------------|--------------------|---------|
| Xiaomi CarWith / OPPO Car+ / vivo Jovi InCar wireless projection | **CarLink → Wireless (Wi-Fi Direct) → Start** | `QPlay-Car` appears in the phone's car-link list; confirm the pairing code and projection starts | [CarLink](#carlink) |
| Same as above, with a USB cable at hand | **CarLink → USB wired**, plug in | Connects on plug-in, returns to standby on unplug; lowest latency | [CarLink](#carlink) |
| Baidu CarLife+ / OPPO Car+ wired | **CarLife → USB wired**, plug in | Projection page shows video; touch and steering-wheel keys work | [Connecting](#connecting) |
| Baidu CarLife+ / OPPO Car+ wireless | **CarLife → Wireless** (Bluetooth paired + same LAN) | Connect once manually in the phone's Car+ app; after that it connects and opens projection automatically | [CarLife](#carlife) |
| Huawei / Honor phone wireless projection | **HiCar → car's built-in hotspot** (disable the factory HiCar first) | QR code or 6-digit PIN accepted; full-screen projection | [HiCar](#hicar) |
| iPhone wireless projection | **CarPlay → Wireless** (Bluetooth-pair the iPhone first) | Projection starts after CarPlay launches on the iPhone | [CarPlay](#carplay) |
| The head unit cannot create a Wi-Fi Direct group | **CarLink car-hotspot mode** (enter hotspot name/password first) or **CarPlay reuse car hotspot** | Phone joins the hotspot and projection starts | [CarLink](#carlink) |

---

## Four links, one entry point

The home screen order is **CarLink / CarLife / HiCar / CarPlay**, with only the transport options relevant to the selected link.

| Link | Phone side | Transport | Status |
|------|------------|-----------|--------|
| **CarLink** (ICCOA) | Xiaomi CarWith, OPPO Car+, vivo Jovi InCar, … | Wireless (Wi-Fi Direct / car hotspot), USB wired | Stable; multi-channel audio separation (music / navigation / ring / call tracks and ducking) verified on a real phone-head-unit setup |
| **CarLife** | Baidu CarLife+, OPPO Car+, … | USB wired (AOA); wireless (Bluetooth paired + same LAN) | Stable: wired verified on a real car (2026-12-18) and wireless verified on a real car (2026-12-29) — video, audio, touch, steering-wheel keys, auto-connect and rotation reconnect |
| **HiCar** | Huawei / Honor phones | Wireless (car hotspot / local hotspot), USB wired | Stable (wireless validated on a Mate 60 Pro, HarmonyOS 4.2) |
| **CarPlay** | iPhone | Wireless (Wi-Fi Direct + AirPlay + MFi / reuse car hotspot), USB | Stable |

All four links are mutually exclusive: only one session may own USB / the radio at a time, and switching tears the previous link down first (the home screen tells you before switching).

---

## Download & install

- **Current release**: **v0.9.67** (versionCode 206, built and signed by GitHub Actions)
- **GitHub Releases**: https://github.com/deku772/QPlay/releases
- **Gitee mirror**: https://gitee.com/deku772/QPlay/releases
- **Project homepage**: https://deku772.github.io/QPlay (English: /en.html)
- A single APK; install it on the head unit. Upgrades install over the old build (same package id).
- If Android reports a signature mismatch, uninstall the old build first (the signing key changed in early versions).
- In-app update only downloads and verifies the APK, then opens the system installer for you to confirm — no silent install.

## Compliance

- QPlay is for **research, learning and development** only; it is not distributed for commercial in-car use and comes with no warranty of any kind.
- **Any safety or legal consequences of using QPlay in a real vehicle are the user's own responsibility.** Using a phone projection while driving violates road-traffic safety law; use it only in safe scenarios such as parked cars or front-seat demos.
- CarPlay is provided by an open-source implementation and **does not use Apple MFi-certified hardware**; SDKs and protocols remain the property of their respective vendors.

## License & derivative works

QPlay is released under **AGPL-3.0**. Derivatives must keep the license, keep attribution (QPlay and upstream Headunit Revived), and provide complete source code to all users. Closed-source rebrands violate the license; we will first ask for compliance, then file GitHub DMCA takedowns and app-store complaints. Full policy: [LICENSE-COMPLIANCE.md](LICENSE-COMPLIANCE.md).

## Updates & feedback

- **GitHub (primary)**: source, [Releases](https://github.com/deku772/QPlay/releases) and [issues](https://github.com/deku772/QPlay/issues). The in-app feedback link points here too.
- **Gitee mirror (China)**: [gitee.com/deku772/QPlay](https://gitee.com/deku772/QPlay); the in-app update check reads this mirror's releases.
- **WeChat**: follow the official account "轻消息" for release notes and compatibility progress.
- **QQ group**: 1135896563 — release notes, compatibility progress and discussion.

---

## Connecting

### CarLink

1. Open QPlay on the head unit, choose **CarLink**, pick wireless or USB wired, tap **Start**.
2. Open the phone's built-in car link: Xiaomi CarWith / OPPO Car+ / vivo Jovi InCar.
3. Select this head unit from the list.

- Wireless prefers **Wi-Fi Direct**: turn the car hotspot off before connecting (they share the radio). 2.4 GHz is preferred by default for compatibility (the 'Prefer 5 GHz' switch is no longer exposed in settings).
- OPPO Car+ supports Wi-Fi Direct only.
- The car-hotspot mode suits phones that join it automatically after pairing. You turn the hotspot on in the car's system settings; QPlay only passes the hotspot name/password to the phone. Enter both under Connection setup (saved on confirm). A mismatch shows "incorrect password" on the phone; leaving them empty means the phone cannot join automatically.
- USB is the most stable and lowest-latency path: plug in to connect, unplug to return to standby.

#### CarLink multi-channel audio separation (on by default, verified in 0.9.26)

- **Separate tracks and software ducking by default**: QPlay creates independent `AudioTrack` instances per ICCOA `AudioType` with distinct playback usages — music `USAGE_MEDIA`, navigation `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`, ringtone `USAGE_NOTIFICATION_RINGTONE`, calls `USAGE_VOICE_COMMUNICATION` (and notification `USAGE_NOTIFICATION`, assistant `USAGE_ASSISTANT`). While navigation speech is actually playing, QPlay directly scales the music track's volume down to **0.3** and restores **1.0** about 0.45s after speech ends — no dependency on the head unit's `audio_policy` and no music interruption. Ordinary toast/notification sounds are not mixed into the head-unit streams.
- **Prerequisite for OPPO / OnePlus Car+**: Car+ decides on the phone whether to stream navigation separately. On the phone's Car+ projection settings open **Sound & XiaoBu Assistant → Volume adjustment mode** and choose **Separate adjustment** (and allow music ducking during navigation), then disconnect and reconnect once. With "Unified adjustment", Car+ mixes navigation into the music stream on the phone before sending, which cannot be un-mixed on the head unit. Equivalent switches for Xiaomi CarWith / vivo Jovi InCar are still to be verified.
- **Custom channel numbers**: under **Settings → Audio channels** you can override each music / navigation / notification / call track to a specific legacy stream number **1–20** (same numbering as HiCar / DiPlay, for head units with vendor-private channels), or turn "Separate audio channels" off to fall back to the legacy behavior.
- Protocol framing, `AudioPlayerMgr` focus behavior and Car+ sender-side `AudioPolicy` multi-track capture analysis (in Chinese): [docs/CarLink多声道分离与Car+协议分析.md](docs/CarLink多声道分离与Car+协议分析.md).

### CarLife (both wired and wireless verified on a real car)

- The entry sits after CarLink. A wireless/wired toggle lives under its tab (stored separately from CarLink's transport preference; wired is the default).
- **USB wired**: plugging in auto-connects and enters projection, unplugging disconnects back to the home screen. Video, audio (music / TTS / voice assistant channels) and reverse touch are verified on a real car; steering-wheel track skip and play/pause work inside the projection page.
- **Wireless**: prerequisites — phone and head unit are **Bluetooth-paired**, both are on the **same LAN** (same Wi-Fi, or either side runs a hotspot), and the phone has Baidu CarLife+ installed.
- First time: on the phone open **Car+ → Connect vehicle → Wireless → Baidu CarLife+** and tap connect once (phone hotspot or car hotspot both work). After one successful wireless connection the phone remembers this head unit; afterwards the head unit wakes CarLife+ over Bluetooth HFP and connects automatically whenever it is on the CarLife wireless tab with Bluetooth and LAN ready.
- Home layout: **Open projection / Disconnect** sit side-by-side at equal size inside the status card, with a wide Wireless / USB wired selector and a three-step guide below; CarLife negotiates **30 fps** by default (matching the official head-unit app) with hardened AES decryption and resync-on-error to prevent block artifacts; **Rotate display** in the top bar reconnects to the new canvas orientation.
- Steering-wheel keys use 0x68008 protocol-code mapping plus phone-reported 0x10026 playback state, so direction always matches the phone; occasional dropped keys are covered by idempotent resend of set bits.
- The shared USB path waits for permission, restarts scanning after approval, resets state on unplug and keeps protocols isolated. With USB plug auto-launch disabled, background plugging no longer triggers a permission dialog; verified on the Redmi test device.

Usage and acceptance checklist: [docs/CarLife连接说明.md](docs/CarLife连接说明.md) (Chinese).

### CarPlay

- Choose **CarPlay**; the iPhone must be Bluetooth-paired first (and be the only paired iPhone).
- Wireless prefers Wi-Fi P2P + AirPlay; if Connection setup is on **car hotspot**, CarPlay reuses the hotspot that is already running on the head unit instead of building P2P (name/password from Connection setup).
- Wired uses USB (IAP2 / NCM).
- Both wireless and USB wired are validated on real hardware.

### HiCar

> **⚠️ Disable the factory HiCar first**: some head-unit ROMs ship with a vendor HiCar (such as `com.mengbo.huaweihicar`, `com.huawei.hicar`) that grabs Bluetooth pairing and the connection-code channel, so QPlay's HiCar cannot connect. The HiCar page detects this and shows a prominent hint. Disable the factory app in system settings, or run `adb shell pm disable-user --user 0 <package>`; the hint disappears once disabled, then follow the steps below.

1. Pair the phone with the head unit over **system Bluetooth** first — without it, HiCar rejects the handshake.
2. Open QPlay, switch to **HiCar**; for wireless choose **car hotspot** or the local hotspot (car hotspot is the default).
3. Tap **Start**, then scan the QR code shown in the home panel with HiCar, or type the 6-digit PIN.
4. After phone-side authentication the projection goes full screen; touch, steering-wheel keys and rotation all reuse the same projection surface as CarLink.

- **Car hotspot** mode: turn the hotspot on in the car's settings first; its name/password must match what you entered under Connection setup → car hotspot. QPlay only passes the credentials to the phone.
- **Local hotspot** mode: QPlay asks the head unit to start a local hotspot (Android 8.0+), so no hotspot is needed beforehand.
- Tested on a Redmi K20 Pro head unit + Huawei Mate 60 Pro (HarmonyOS 4.2.0.223); USB wired is wired up but not yet validated on device.

---

## FAQ

Troubleshoot by symptom, starting with the most likely causes:

### Phone cannot find the head unit / stuck on the pairing code

- Discovery uses BLE advertising (UUID `0xFCFB`), independent of Wi-Fi. Make sure head-unit Bluetooth is on and no factory car-link app is occupying the advertising channel.
- Open "Device info & logs" and check `[Bluetooth / BLE]`: `leAdvertiser=NULL` or fallback advertising error 5 means the chip cannot do BLE advertising — use USB wired on that head unit.
- On the wireless track, the car hotspot and Wi-Fi Direct are mutually exclusive; in hotspot mode, enter the correct hotspot name and password under Connection setup first.

### Wireless connects, then stalls while building Wi-Fi, or reports 10003 / 10008

- Turn off the car's system hotspot and confirm **2.4 GHz preferred** is selected (older head units have a weak 5 GHz radio and often fail group creation); and retry.
- If a previous failure left a stale P2P group, enable wireless-failure self-heal on the matching device profile, or restart Wi-Fi and retry.
- Still failing? Plug in a USB cable and switch to the wired path: it does not depend on Wi-Fi group formation. See [docs/低端车机适配说明.md](docs/低端车机适配说明.md) for the phase-by-phase reference (Chinese).

### Paired, but black screen, artifacts or stutter

- On the home screen lower the resolution to **1080p / 720p**, the frame rate to **30 fps**, and switch codec to **H.264** (older head-unit HEVC decoders often fail); reconnect for the change to take effect.
- Check whether full-screen mode / screen margins are causing touch-coordinate offset.

### Video works, no audio

- The music stream needs system audio focus; if another app holds it, pause the other source and reconnect.
- CarLife's three audio channels (music / TTS / voice assistant) vs. Bluetooth output: [docs/CarLife连接说明.md](docs/CarLife连接说明.md) (Chinese).

### CarLife drops shortly after connecting / steering-wheel keys do nothing

- On wired, try an original USB cable and make sure the USB permission dialog was accepted; some head units trigger false unplugs on SD-reader restart (AOA filtering is already in place).
- For steering-wheel keys see "Settings → Key mapping / Steering wheel"; CAN-channel and bridge notes for "wecarflow" ROMs are in [HANDOFF.md](HANDOFF.md).

### HiCar reports authentication failure or cannot connect

- Disable the factory HiCar first to release Bluetooth and the connection-code channel; the phone must be paired in **system Bluetooth**, otherwise the authentication handshake is rejected.
- In "car hotspot" mode, confirm the hotspot name/password matches Connection setup → car hotspot.

### Before filing an issue, please include

1. Head unit "Device info & logs" → "Copy all" (plain text, redacted — no hotspot password or credentials);
2. If you can scan a QR code, use offline log QR export — scan with your phone to restore the full log without joining the head unit's network;
3. Your head-unit model, Android version, ABI, which link, wireless or USB, when the problem occurred, and **whether USB wired works** (this separates radio issues from SDK/decoder issues).

---

## Docs & updates

- [Changelog](CHANGELOG.md) · [Full version-by-version history](source/CHANGELOG-zh.md) · [Earlier release notes](docs/releases/)
- [Contributing & README maintenance policy](CONTRIBUTING.md)
- [Low-end head-unit adaptation](docs/低端车机适配说明.md) · [CarLife connection guide](docs/CarLife连接说明.md) · [HiCar integration](docs/HiCar集成方案.md) (Chinese)
- [CarLink multi-channel audio separation and Car+ protocol analysis](docs/CarLink多声道分离与Car+协议分析.md) (Chinese)
- [Build conventions](docs/编译约定.md) · [Release process](docs/发版流程.md) · [Handoff notes](HANDOFF.md) (Chinese)

---

## Head-unit compatibility

QPlay's goal is "one Android 6.0+ head unit, one APK, ready to use" — no root, no flashing, no external box (4.1+ installs; 5.x supports BLE discovery only; see head-unit requirements). It also works around systemic low-end head-unit defects:

- Chips without BLE extended advertising: a compatible legacy advertising frame is sent in parallel so the phone can still discover the car.
- Head units that restrict hotspot APIs: declares Wi-Fi P2P only, avoiding system-level hotspot APIs.
- Laggy touch: gestures are captured and locked, coordinates are corrected against real Surface pixels.
- Diagnosable crashes: the crash screen shows the version and full stack trace.
- 32-bit / old-Android compatibility: installs on 4.1+ (5.x native libs load via the bundled atfork shim), fully functional on 6.0+, tested across 7.0–14; arm64-v8a and armeabi-v7a dual ABI.

Using an Android phone or tablet as a head unit works the same way. **A minimal phone-side companion app is planned** so Android phones without a native car link can join too.

---

## Features

- Four modes — CarLink / CarLife / HiCar / CarPlay — switched from four large mode cards on the dark-blue bento home screen, plus a bottom quick-action bar for hotspot, audio channels, auto-connect and device logs; CarLife offers wireless (Bluetooth paired + same LAN, automatic after the first manual connection) and USB wired.
- Wireless (Wi-Fi Direct / car hotspot / local hotspot) and USB wired transports.
- HiCar QR code and PIN embedded in the home panel; car hotspot, band and head-unit Bluetooth address configured and persisted under Settings → HiCar.
- CarPlay can reuse the car hotspot, so older head units without Wi-Fi Direct can still connect an iPhone.
- 2K / 1080p / 720p / custom resolution, 30 / 60 fps, H.264 / H.265 and cast DPI all use large full-width button groups on the home page; wireless defaults to 2.4 GHz first for compatibility.
- CarLink multi-channel audio separation by default: music / navigation / ringtone / call tracks with software ducking on navigation prompts; custom channel numbers (1–20) under Settings → Audio channels.
- Reverse touch (UIBC), steering-wheel key forwarding, audio return with a jitter buffer; for CAN-based steering wheels (e.g. Chery "wecarflow" ROMs) a built-in CAN bridge forwards keys even when the system consumes them before Android.
- Car hotspot and Wi-Fi Direct are strictly exclusive: AP mode never issues any Wi-Fi Direct action.
- Rotation follows the negotiated canvas: portrait stays portrait, landscape stays landscape, no stretching; rotating restarts the session so the phone re-encodes.
- Auto pairing code, re-advertise watchdog, session arbitration and AOA residue hint.
- Head-unit IP:5555 shown on screen for direct `adb connect`.
- Built-in hotspot tool, voice-engine power saving, root-channel toggle (LAN port 23 stays blocked).
- Bilingual UI, in-app update check.

---

## Build

JDK 21 and the Android SDK are required:

```bash
cd source
./gradlew assembleGithubDebug      # debug build
./gradlew assembleGithubRelease    # signed release build
```

Outputs land in `source/app/build/outputs/apk/github/{debug,release}/`.

## Layout

| Path | Contents |
|------|----------|
| `index.html` | Project homepage (GitHub Pages) |
| `source/` | Android head-unit app (Kotlin + some Java) |
| `docs/` | Compatibility notes, protocol write-ups, design evaluations |
| `CHANGELOG.md` | Changelog index; full version history in `source/CHANGELOG-zh.md` |
| `CONTRIBUTING.md` | Contributing guide and README maintenance policy |
| `releases/` | SHA-256 of each APK |
| `marketing/` | Release artwork |
| `decompiled-sdk/` | Decompiled SDK reference (research only) |
| `tools/` | Release and self-check scripts |

---

## Roadmap

- More CarLife wired vehicle compatibility validation; wireless compatibility across more phone models (Xiaomi CarWith, vivo, …).
- HiCar USB wired validation and stability work.
- Minimal phone-side companion app for Android phones without a native car link.
- More head-unit models and low-end performance work.

## License & credits

Released under **AGPL-3.0** — see [LICENSE](LICENSE). Bundled GPL-3.0 components are described in [CARPLAY-STACK-NOTICE.txt](source/app/src/main/assets/CARPLAY-STACK-NOTICE.txt).

Open-source projects this work builds on:

- Headunit Revived (andrerinas) — the upstream this fork grew from
- OpenHC (GGBondLab, GPL-3.0) — HiCar subsystem port source
- wheelplay (fython, GPL-3.0) — CarPlay / AirPlay stack
- CarOne (taksssss, GPL-3.0) — CarLife+ protocol reference and partial implementation source
- DiPlay, xcertplay 5415 — CarPlay / MFi references
- BYDMate (AndyShaman) — BYD HUD reference

SDKs and libraries: ICCOA CarLink SDK (Xiaomi CarWith), Baidu CarLife SDK, BouncyCastle, jMDNS, EasyLogger, AndroidX and Material Components.

CarPlay is provided by an open-source implementation and **does not use Apple MFi-certified hardware**; use at your own risk. SDK copyrights remain with their vendors.

## Donation wall

If QPlay helped you, you can support it from the About screen. Every donor's name will be engraved here:

<!-- Donations: append as - name (date) -->
- 姜健 (2026-12-09)
- 2024 (2026-12-11)
- 深蓝 (2026-12-18, 30 元)
- 稀饭.exe (2026-12-19, 10 元)
- Xxiner (2026-12-25, 5 元)
- 鑫森 (2026-12-26, 3 元)
- 眼里没水 (2026-12-27, 1 元)
- KK（休假版） (2026-12-29, 1 元)
- 周末愉快 (2027-01-02, 5 元)
- 十二 (2027-01-02, 6.66 元)
- 卢涵Rn (2027-01-02, 10 元)
- 诩 禾 (2027-01-02, 2 元)
- 。。。。。 (2027-01-02, 1 元)

## Credits & community

<details>
<summary>Expand for contributor and real-vehicle testing credits</summary>

Thanks to everyone in GitHub Issues, the QQ group and the WeChat account who contributed real-vehicle logs, model adaptation and retest feedback, and to the authors of upstream Headunit Revived and the open-source protocol stacks — your field records are why QPlay covers so many head-unit and phone combinations. Contributions and adaptation notes are welcome via [CONTRIBUTING.md](CONTRIBUTING.md).

</details>

## Star history

Thanks to everyone who starred ⭐ QPlay!

[![Star History Chart](https://api.star-history.com/svg?repos=deku772/QPlay&type=Date)](https://www.star-history.com/?repos=deku772%2FQPlay&type=Date)

> AI-generated
