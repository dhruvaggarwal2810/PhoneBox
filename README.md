# PhoneBox — Smart Ambient Desk Display

**Designed by Dhruv Aggarwal**

A lightweight, tablet-first ambient desk companion for an **HP 7 Plus (Android 4.2.2 Jelly Bean, API 17, 1024×600)** paired with a Windows desktop companion (`music_agent.exe` + Python NDJSON/HTTP bridge). Renders clocks, 49 local wallpapers, focus timers, desk pets, notes, and music progress natively on the tablet so PC CPU stays near `0%`.

---

## Previews

![PhoneBox Home Dashboard](docs/previews/01-home.jpg)

| Apple Music & Synced Lyrics | StandBy Night Glass Clock |
| :---: | :---: |
| ![Music & Synced Lyrics](docs/previews/03-music-lyrics.jpg) | ![Night Glass Clock](docs/previews/02-clock-nightglass.jpg) |

| Stream Deck App Launcher | Interactive Desk Pets (EMO, Eilik & Animals) |
| :---: | :---: |
| ![Apps Stream Deck](docs/previews/04-apps-deck.jpg) | ![Desk Pet Companion](docs/previews/05-robot-pet.jpg) |

---

## Features & Architecture

- **[`phonebox-android/`](phonebox-android/) (Native API 17 App — v2.5.1)**
  - **14 Local Clock Faces:** Orange, Analog Green, Hub, Minimal, Calendar, Glass, Weather, World Clock, Blush, Modular, Playful, Night, Night Glass, and Night Curve.
  - **49 Offline `1024×600` Wallpapers (`ARGB_8888`):** Bundled inside `assets/wallpapers/` for crystal-clear display and full offline operation with zero laptop load, plus permanent `saved_photos/` storage for personal depth-effect photos & albums.
  - **Apple Music & Word-by-Word Lyrics:** Adaptive gradient backdrop, seek scrubber, Shuffle/Repeat/Volume controls, `Aa` lyric scaling, Plain/Synced toggle, timing offset, and enhanced word-level sync.
  - **5 Interactive Desk Pets:** `EMO`, `Eilik`, `Mochi Cat`, `Biscuit Puppy`, and `Boba Panda` with auto-reactions to music playback, focus sessions, and touch petting.
  - **Stream Deck Launcher:** 12 one-tap Windows shortcuts (Chrome, File Explorer, ChatGPT, Antigravity, Gemini, Claude, YouTube, Elivate.in, Calculator, Apple Music, Spotify, Notepad) with custom rounded vector icons plus system macros.
  - **Transport & Storage:** Persistent Wi-Fi TCP delta stream + UDP LAN discovery + HTTP fallback + USB ADB support, offline Focus/Notes/To-Do conflict protection, and lazy screen initialization.
  - Built APK: [`phonebox-android/dist/PhoneBox.apk`](phonebox-android/dist/PhoneBox.apk) (build script: [`build-apk.ps1`](phonebox-android/build-apk.ps1)).

- **[`phonebox-lite/`](phonebox-lite/) (Windows Companion & Browser Fallback)**
  - Compiled `.NET 4` `music_agent.exe` (`~44 MB`, `0%` idle CPU) + Python companion (`server.py`, `native_bridge.py`, `media.py`), suspending SMTC polling on non-media ambient screens and shutting down Chromium when running Native Tablet Mode.
  - Includes ES5 Browser Fallback (`static/`), pairing setup page (`/setup`), 1-click [`PhoneBox Control.ps1`](phonebox-lite/PhoneBox%20Control.ps1), [`allow-firewall.ps1`](phonebox-lite/allow-firewall.ps1), and Python + Playwright test suites (`tests/`).

---

## Quick Start

1. Run `phonebox-lite\Start PhoneBox Lite.cmd` (or `python phonebox-lite\server.py --port 8780`).
2. On your Android tablet, download `http://<PC-IP>:8780/download/PhoneBox.apk` (or open `http://<PC-IP>:8780/` in Browser Fallback mode) and enter the 6-digit pairing PIN shown in Setup.
3. Run `phonebox-lite\allow-firewall.ps1` once as Administrator if Windows Firewall blocks Private Wi-Fi traffic on ports `8780`/`8781`.
