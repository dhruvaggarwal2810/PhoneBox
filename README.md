# PhoneBox — Smart Ambient Desk Display

**© 2026 Dhruv Aggarwal · All rights reserved** ([GitHub @dhruvaggarwal2810](https://github.com/dhruvaggarwal2810))

PhoneBox transforms a Windows desktop + **HP 7 Plus tablet (Android 4.2.2 Jelly Bean, API 17, 1024×600)** into an Apple HomeView / StandBy / Apple Music–inspired smart ambient desk companion.

The native Android client renders clocks, wallpapers, lyrics, desk pets, widgets, focus timers, and animations locally on the tablet so your Windows PC stays quiet (**~90 MB RAM, ~0% CPU, 0 MB Chromium in Native Mode**, down from `434.67 MB` in Browser/Desktop Mode).

---

## Previews

![PhoneBox Home Dashboard](docs/previews/01-home.jpg)

| Apple Music & Word-by-Word Lyrics | StandBy Night Glass Clock |
| :---: | :---: |
| ![Music & Synced Lyrics](docs/previews/03-music-lyrics.jpg) | ![Night Glass Clock](docs/previews/02-clock-nightglass.jpg) |

| Stream Deck App Launcher | Interactive Desk Pets Companion |
| :---: | :---: |
| ![Apps Stream Deck](docs/previews/04-apps-deck.jpg) | ![Desk Pet Companion](docs/previews/05-robot-pet.jpg) |

---

## Complete Feature Overview

### 1. Home Screen & Customization (`HomePanel`)
- **4 Home Layouts:** `Desk 2×2`, `Modular`, `Minimal`, and `Photo` (responsive in both **1024×600 Landscape** and **600×1024 Portrait**).
- **Live PC Telemetry Tiles:** Real-time CPU %, Memory usage (GB & %), System Drive free GB, and Network download/upload throughput.
- **Widgets & Controls:** Tick-Ring Hero Clock with Focus shortcut pill, local Photo Showcase tile, Crimson Apple Music card with live album art & play/pause toggle.
- **Smart Day Routines:** Optional schedule-aware `Morning`, `Work`, `Evening`, and `Night` mode adaptation + 7 color themes (`Midnight`, `Silver`, `Cream`, `Ocean`, `Sage`, `Warm`, `Blush`).

### 2. 16 Standalone Clock Faces (`ClockCanvasView`)
- **Minimal / Bold:** `Orange` stacked hours, `Minimal` (with subtle concentric sonar rings), `Modular` (time + weather + music + focus), `Hub` (date + analog dial + shortcuts + weather).
- **Kinetic & Dot-Matrix Motion Faces:** **`Kinetic`** (sliding multi-gradient architectural louvers) and **`Matrix`** (pitch-black Swiss diamond halftone dot matrix with **© Dhruv Aggarwal** corner hairline).
- **Analog & Artistic:** `Analog` (`Green` classic sweep), `Blush` angled dial, `Playful` seasonal illustration.
- **Utility & Atmospheric:** `Calendar` (full monthly grid), `Weather` (`Sky` with temp, H/L, humidity, wind, sunset), `World` (New Delhi, London, Tokyo, New York).
- **Glass & Low-Light Night Faces:** `Liquid` (`Glass` with animated vertical fluted/reeded glass ribs), `Night` (ultra-dark red numerals), `Night Glass` (frosted glass orb clock), and `Night Curve` (arched gradient display).
- Supports **12h / 24h**, software night dimming (`Night / Dim / Dark`), and lightweight motion-graphics backdrops (`Home` reeded prism, `Music` resonance halftone matrix, `Focus` mint-orbit metaballs, `Horoscope` stardust, `Apps` emerald matrix — automatically static in `Eco` mode).

### 3. Photos & Depth Wallpapers (`PhotosPanel` & `AssetCache`)
- **49 Built-in `1024×600` Wallpapers:** Stored directly inside the Android APK (`assets/wallpapers/`, 4:4:4 crisp JPEG + **32-bit `ARGB_8888`** decoding) — works **100% offline with zero laptop usage**.
- **Categories & Slideshow:** Filter by `All`, `Nature`, `Sky`, `Flowers`, `Glass`, `City`, `Abstract`, `Ocean`, `Minimal`, and `Album`, plus 20-second slideshow timer.
- **Depth Clock & Personal Albums:** Supports desktop-uploaded personal background photos + transparent PNG foreground depth cutouts rendered in front of the clock numerals, permanently saved in `saved_photos/` on tablet flash.

### 4. Music Player & Word-by-Word Synced Lyrics (`MusicPanel`)
- **Windows SMTC & Automatic Cover Recovery (`music_agent.exe` + `server.py`):** Compiled `.NET 4` WinRT helper reads Windows playing track metadata, timeline position, playback source app, CoreAudio master volume/mute, shuffle, repeat, and late-loading album artwork (`40`-step retry + `System.Drawing` JPEG normalization), with automatic **iTunes / Deezer cover fallback** and broken-decode client retry when apps omit embedded artwork.
- **Source-Aware Lyric Sync (`AM +2.75s` vs `YT +0.00s`):** Automatically detects playback source (`AppleMusic` vs `Chrome`/`Edge`/YouTube/`Spotify`) and keeps per-source calibration offsets so YouTube lyrics stay locked to vocals without jumping ahead while Apple Music keeps its SMTC compensation.
- **Apple Music Split UI:** Blurred/tinted adaptive background sampled from artwork, rounded art card, custom capsule seek bar, real-time equalizer bars, Shuffle/Repeat/Prev/Play-Pause/Next & Volume `− / Mute / +`.
- **Interactive Lyrics:** Cached locally per track (`lyrics_cache`), auto-scrolls with stale-response protection, supports **word-by-word highlight** (`words` timing), tap-any-line to seek, `Aa` font scaling (`S / M / L`), `Plain / Sync` toggle, manual timing offset (`±0.25s`), manual reload, and full-screen expanded lyrics.

### 4b. Personalized Horoscope Window (`HoroscopePanel`)
- **Personalized for 28 Oct (Scorpio ♏):** Displays an animated Scorpius constellation sky (with pulsing Antares star), daily reading card, Lucky Number / Color / Mood tiles, and **Love / Career / Energy** alignment meters without cluttering the screen with other signs.
- **Live + Offline Daily Engine:** Fetches and caches daily Scorpio horoscopes on the companion (`GET/POST /api/horoscope`, cached once per day) with a seeded offline generator on both Windows and Android so readings remain available offline.

### 4c. Gesture Navigation & Smooth Screen Transitions
- **Left/Right Swipe Across Windows:** Swipe left or right anywhere outside horizontal sliders/pickers to switch cleanly across windows with hardware-accelerated slide + fade transitions (`ViewPropertyAnimator` on Android, CSS slide keyframes in browser fallback, disabled automatically in `Eco` performance mode).

### 5. 5 Interactive Desk Pets (`RobotCanvasView`)
- Switch anytime between **EMO** (skateboard cube robot), **Eilik** (tabletop companion), **Mochi Cat**, **Biscuit Puppy**, and **Boba Panda**.
- Autonomous idle blinking/floating + live reactions to music beats, active focus sessions, manual gestures (`Auto`, `Wave`, `Love ♥`, `Dance ♪`, `Sparkle ★`, `Sleepy`), and touch petting with floating particles & speech bubbles.
- Permanent top-right `Menu · Pets` button + swipe/tap dock reveal so navigation is never hidden.

### 6. Stream Deck App Launcher (`AppsPanel`)
- **15 Authentic Vector-Icon Tiles:** Chrome Browser, Windows File Explorer, ChatGPT, Antigravity, **GitHub (`@dhruvaggarwal2810`)**, Google Gemini, Claude, YouTube, Elivate.in, PC Settings, Calculator, Apple Music, Spotify, Notepad, and Snip Screen (`© 2026 Dhruv Aggarwal · All rights reserved`), plus a quick GitHub profile link in Settings.
- **System Macros:** One-tap `Desktop`, `Task View`, `Mic Mute`, `PC Mute`, and `Lock PC` protected by 64-char pairing-key validation & command allow-lists.

### 7. Focus Timer, Notes & Checklist (`FocusPanel` & `NotesPanel`)
- **Deadline-Persisted Focus Timer:** `25m`, `50m`, `5m`, and `15m` presets synchronized between PC and tablet.
- **Offline Queue Protection:** Notes, To-Do checklist items, and Focus edits made while disconnected set pending flags (`note_pending`, `todos_pending`, `focus_pending`) and flush cleanly upon reconnect instead of being overwritten.

### 8. Dual-Mode Tablet-First Architecture & Transport (`SyncEngine` & `native_bridge.py`)
- **Zero-Config Networking:** UDP LAN/Hotspot broadcast auto-discovery (`8781`), persistent Wi-Fi TCP NDJSON delta push stream (`8781`), HTTP `/api/lite` compatibility fallback (`8780`), and optional USB ADB forwarding (`connect-usb.ps1` / `adb forward tcp:8783`).
- **Performance Modes:** `Eco`, `Balanced`, and `Visual` animation scaling, plus `3-thread` bounded decode pool and lazy tab creation in `MainActivity`.
- **Browser Fallback:** Full ES5 web fallback (`viewer.html` + `homeview.html`) runs on legacy browsers or previews Desktop Mode at `http://127.0.0.1:8780/`.

---

## Measured PC Resource Footprint

| Mode | Measured Companion RAM | Measured CPU (2s avg) | Notes |
| --- | ---: | ---: | --- |
| Legacy Browser / Desktop Chromium Mode | `434.67 MB` | Continuous render/capture | Headless Chromium renderer + JPEG frames |
| Native Companion v2.3.0 (`server.py` + `music.ps1`) | `160.50 MB` | `0.30%` | PowerShell WinRT host (~112 MB alone) |
| **Native Companion v2.5.1 (`server.py` + `music_agent.exe`)** | **`90.18 MB`** | **`0.00%`** | `46.02 MB` Python + `44.16 MB` `.NET 4` helper (`0 MB` Chromium) |
| **Offline Tablet Only** (PC app stopped) | **`0 MB`** | **`0.00%`** | Clocks, 49 photos, 5 pets, Focus & Notes work offline |

---

## Repository Contents

```text
PhoneBox/
├── README.md                          # Project overview, previews & documentation
├── LICENSE                            # Proprietary & Exclusive Copyright © 2026 Dhruv Aggarwal
├── .gitignore                         # Excludes .local/, build/, node_modules/, *.jks, logs
├── docs/previews/                     # Verified UI screenshots shown above (01..05 .jpg)
│
├── phonebox-android/                  # Native Android API 17 Java Application (v2.7.1)
│   ├── AndroidManifest.xml            # versionCode 29 (2.7.1), minSdk 17, targetSdk 28
│   ├── build-apk.ps1                  # aapt2 + javac 8 + d8 + zipalign + apksigner pipeline
│   ├── connect-usb.ps1                # Optional USB ADB tunnel helper (tcp:8783)
│   ├── dist/PhoneBox.apk              # Signed v1/v2/v3 APK (~7.8 MB w/ offline photos)
│   ├── assets/wallpapers/             # 49 crisp 1024x600 wallpapers + catalog.json
│   ├── res/                           # Adaptive icons & dark Material theme resources
│   └── src/main/java/com/phonebox/lite/
│       ├── MainActivity.java          # Fullscreen ambient lifecycle, lazy tabs, swipe slide transitions & dock gestures
│       ├── SyncEngine.java            # UDP discovery, TCP NDJSON stream, source-aware lyrics & Horoscope sync
│       ├── AssetCache.java            # Bundled asset reader, saved_photos/, 32-bit LRU decoder
│       ├── ClockCanvasView.java       # 16 local hardware-accelerated Canvas clock faces (incl. Kinetic & Matrix)
│       ├── RobotCanvasView.java       # 5 animated desk pets & particle system
│       └── DashboardViews.java        # Motion-graphics Home, Music, Focus, Horoscope, Apps (5x3 vector logos), Photos, Notes & Settings
│
└── phonebox-lite/                     # Lightweight Windows Companion & Web Fallback
    ├── server.py                      # HTTP server, WindowsStats, Horoscope API, LRCLIB lyrics, iTunes/Deezer cover fallback
    ├── native_bridge.py               # UDP beacon (8781), TCP NDJSON delta broadcaster & USB bridge
    ├── media.py                       # Media subprocess manager, shortcut launcher & SMTC auto-suspend
    ├── music_agent.cs / .exe          # Compiled .NET 4 WinRT SMTC & CoreAudio bridge + artwork retry/normalizer (~44 MB)
    ├── music.ps1                      # PowerShell fallback SMTC helper
    ├── renderer.py / render-worker.js # On-demand Playwright Chromium Desktop Mode fallback renderer
    ├── Start PhoneBox Lite.cmd        # Double-click Windows launcher
    ├── PhoneBox Control.ps1 / .vbs    # Dark desktop start/stop controller UI
    ├── allow-firewall.ps1             # Opens Windows Firewall TCP 8780/8781 & UDP 8781 (Private)
    ├── static/                        # ES5 Tablet WebView UI (viewer.html/js), Desktop Home (homeview), Setup UI & wallpapers
    └── tests/                         # Python unit/integration tests + Playwright Chromium browser tests
```

---

## Quick Start & Build

### Run on Windows + Android Tablet
1. Launch `phonebox-lite\Start PhoneBox Lite.cmd` (or `python phonebox-lite\server.py --port 8780`).
2. Run `phonebox-lite\allow-firewall.ps1` once as Administrator if Windows Firewall blocks local Wi-Fi traffic on Private networks.
3. On your tablet, open `http://<PC-IP>:8780/download/PhoneBox.apk` to install the native APK (or open `http://<PC-IP>:8780/` for the Browser Fallback UI) and pair with the 6-digit PIN from Setup.

### Rebuild APK & Run Tests
```powershell
# Rebuild signed Android API 17 APK (dist\PhoneBox.apk)
powershell -ExecutionPolicy Bypass -File .\phonebox-android\build-apk.ps1

# Run backend + native bridge unit tests
cd .\phonebox-lite
python -m unittest discover -s tests -p "test_*.py" -v

# Run Playwright fallback browser tests
npx playwright test --reporter=list
```

### Core integration contract

Paired clients can inspect `GET /api/core/v1/capabilities` and fetch a compact UI-independent state document from `GET /api/core/v1/snapshot`. Native mode reports its active screen and performance mode so telemetry and Windows media work remain dormant when they are not needed; pausing the Android app reports an `idle`/`eco` lease.

---

**© 2026 Dhruv Aggarwal · All rights reserved.** See [LICENSE](LICENSE).
