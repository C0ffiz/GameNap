# Twitch Drops Miner — Android

[![Build](https://github.com/C0ffiz/TwitchDropsMiner-Android/actions/workflows/build-android.yml/badge.svg)](https://github.com/C0ffiz/TwitchDropsMiner-Android/actions/workflows/build-android.yml)
[![Release](https://img.shields.io/github/v/release/C0ffiz/TwitchDropsMiner-Android?label=latest)](https://github.com/C0ffiz/TwitchDropsMiner-Android/releases/latest)
[![Android](https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-brightgreen?logo=android)](https://github.com/C0ffiz/TwitchDropsMiner-Android/releases/latest)
[![Python](https://img.shields.io/badge/Python-3.11-blue?logo=python)](https://www.python.org/)

An Android app that mines Twitch channel point drops automatically — runs in the background, claims drops, and keeps you notified without touching your desktop.

Based on [JourneyDocker/TwitchDropsMiner](https://github.com/JourneyDocker/TwitchDropsMiner), rewritten for Android using Python + [Kivy](https://kivy.org/) / [KivyMD](https://kivymd.readthedocs.io/).

---

## Screenshots

<p align="center">
  <img src="https://github.com/user-attachments/assets/107b23e4-7bd8-4c0f-92e5-8e1bec81fc38" width="18%" />
  <img src="https://github.com/user-attachments/assets/879fda21-58df-4198-92c7-cd4c2b88948d" width="18%" />
  <img src="https://github.com/user-attachments/assets/0fd5372f-63c6-4856-b50c-f5d10cc92851" width="18%" />
  <img src="https://github.com/user-attachments/assets/4231a1a6-7804-4a6d-84f1-e93147cf28cf" width="18%" />
  <img src="https://github.com/user-attachments/assets/971ad2ee-c40e-4b7d-a480-b8f8c3206627" width="18%" />
</p>

---

## Features

- **Automatic drop mining** — watches eligible channels, claims drops the moment they unlock
- **Several drops at once** — Twitch counts watch time on one stream at a time, but every campaign that stream is eligible for progresses together; the Main tab and the notification list them all
- **Login on Twitch's own page** — in-app web login (OAuth implicit grant, like upstream); the app never sees your password
- **Inventory tab** — filters (linked accounts, active now, upcoming), game cover, dates, rewards and progress per drop, link-account shortcut, **pause/resume per campaign**
- **Game exclusion list** — in Settings, or "Never mine" from a campaign
- **Channels tab** — tracked channels, live status, and which drops each one progresses
- **Logs tab** — real-time engine log; tap a line to copy it, or copy everything
- **Foreground service** — keeps mining alive when the app is backgrounded or the screen is off
- **Wake lock** — prevents the CPU from sleeping mid-watch
- **Auto-claim** — configurable toggle in Settings
- **Portrait-only UI** — clean Material You design via KivyMD 2

---

## Requirements

| | |
|---|---|
| **Android** | 7.0 Nougat (API 24) or higher |
| **Architecture** | `arm64-v8a` (64-bit, most phones) or `armeabi-v7a` (older 32-bit phones) |
| **Internet** | Required (Twitch API + WebSocket) |

> Tested on **Samsung Galaxy S23 FE** running Android 14 (One UI 6.1).

---

## Install

1. Go to the [**Releases**](https://github.com/C0ffiz/TwitchDropsMiner-Android/releases/latest) page.
2. Download `TwitchDropsMiner-<version>-arm64-v8a.apk` (most phones). On an older
   32-bit phone, use `…-armeabi-v7a.apk`. `…-debug.apk` is a debug build with both.
3. On your Android device, allow **Install unknown apps** for your browser / file manager, then open the APK.
4. Launch **TwitchDropsMiner**, tap **Log in with Twitch** and sign in on Twitch's page.
5. Mining starts automatically once logged in.

---

## How it works

```
App start
  │
  ├─ Saved token found ──► validate token ──► start mining
  │
  └─ No token ──► "Log in with Twitch"
                    │
                    ├─ Twitch login page in an in-app WebView
                    ├─ Twitch redirects to twitch.tv/#access_token=…
                    └─ Token captured ──► save token ──► start mining
                              │
                              ▼
                    Mining loop (runs in background)
                      • Fetch inventory (campaigns + drops)
                      • Find best eligible channel to watch
                      • Watch via WebSocket + HTTP heartbeat
                      • Claim drop when progress reaches 100%
                      • Repeat
```

---

## Build from source

**Requirements:** Linux (Ubuntu/Debian; or WSL2 on Windows), Python 3.10+.

```bash
tools/setup_android_build.sh                       # JDK, Android SDK + NDK r28c, pinned python-for-android, buildozer
tools/build_apk.sh                                 # debug APK, both ABIs  → dist/TwitchDropsMiner-<version>-debug.apk
ARCH=arm64-v8a tools/build_apk.sh release          # → dist/TwitchDropsMiner-<version>-arm64-v8a.apk
ARCH=armeabi-v7a tools/build_apk.sh release        # → dist/TwitchDropsMiner-<version>-armeabi-v7a.apk
```

Release APKs are signed with the keystore given in `P4A_RELEASE_KEYSTORE`,
`P4A_RELEASE_KEYSTORE_PASSWD`, `P4A_RELEASE_KEYALIAS` and `P4A_RELEASE_KEYALIAS_PASSWD`
(otherwise with the local debug key). Android only installs an update signed with
the same key as the installed app: keep the keystore and its passwords safe.

On networks where GitHub `/archive/` downloads are blocked but `git clone` works,
run `tools/fetch_p4a_sources.sh` once before building.

### Releases

Pushing a tag `vX.Y.Z` makes the GitHub Actions workflow build the arm64-v8a and
armeabi-v7a release APKs plus the debug APK and publish them as a GitHub release.
For releases signed with your key, add the repository secrets
`ANDROID_KEYSTORE_BASE64` (base64 of the keystore file), `ANDROID_KEYSTORE_PASSWORD`,
`ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD` (Settings → Secrets and variables → Actions).

### Development without a device

```bash
pip install aiohttp certifi pytest
python -m pytest tests/ -q              # offline tests (network retries, multi-drop logic)
python tools/headless.py --minutes 10   # run the mining engine against the real Twitch API
```

`tools/headless.py` runs the exact `core/` code the APK ships, without Kivy: log in
through the printed Twitch address (paste back the final `#access_token=` URL), then
watch it fetch the inventory, gather channels and mine. `tools/ui_preview.py` renders every screen with sample data and saves
screenshots (`xvfb-run python tools/ui_preview.py` on a headless machine).
`tools/make_artwork.py` regenerates the loading screen and icon in `assets/`.

---

## Roadmap

- [ ] Language selection in Settings
- [x] More detailed drop info in the Inventory tab
- [x] Filters in the Inventory tab
- [x] Game exclusion list (priority list still to do)
- [ ] Test and verify compatibility across more Android devices and manufacturers

---

## Credits

- **Original project:** [DevilXD/TwitchDropsMiner](https://github.com/DevilXD/TwitchDropsMiner)
- **Desktop reference:** [JourneyDocker/TwitchDropsMiner](https://github.com/JourneyDocker/TwitchDropsMiner)


