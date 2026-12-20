# PhoneBox (HP 7 Plus Ambient Desk Display)

Designed by **Dhruv Aggarwal**

Lightweight, tablet-first ambient desk display system for an **HP 7 Plus (Android 4.2.2 Jelly Bean, API 17, 1024×600)** paired with a Windows desktop companion.

## Repository Structure

- [`phonebox-android/`](phonebox-android/): Native Android API 17 application (`v2.5.1`) featuring 14 local Canvas clock faces, 49 offline bundled `1024×600` wallpapers (`ARGB_8888`), 5 interactive Canvas desk pets (`EMO`, `Eilik`, `Mochi Cat`, `Biscuit Puppy`, `Boba Panda`), Apple Music split view with word-by-word synced lyrics, Home dashboard layouts (`Desk 2x2`, `Modular`, `Minimal`, `Photo`), Stream Deck app shortcuts with custom vector logos, Focus timer, Notes, Checklist, and Wi-Fi TCP / USB ADB transport.
  - Built APK: `phonebox-android/dist/PhoneBox.apk`
  - Build script: `phonebox-android/build-apk.ps1`
- [`phonebox-lite/`](phonebox-lite/): Lightweight Windows companion (`server.py`, `native_bridge.py`, `media.py`, `.NET 4` `music_agent.exe`) + responsive Browser Fallback UI (`static/`), pairing setup (`http://127.0.0.1:8780/setup`), Windows firewall helper (`allow-firewall.ps1`), desktop controller (`PhoneBox Control.ps1` / `Start PhoneBox Lite.cmd`), and Python + Playwright test suites (`tests/`).

## Quick Start

1. Start `phonebox-lite\Start PhoneBox Lite.cmd` (or `python server.py --port 8780`).
2. On the tablet, download `http://<PC-IP>:8780/download/PhoneBox.apk` (or open `http://<PC-IP>:8780/` in Browser Fallback mode) and enter the 6-digit pairing PIN.
3. Run `phonebox-lite\allow-firewall.ps1` as Administrator once if Windows Firewall blocks local Wi-Fi traffic on Private networks.
