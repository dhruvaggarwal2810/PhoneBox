# PhoneBox Desktop Display

A desk display for an **HP 7 Plus running Android 4.2.2**. Desktop Mode renders on a Windows computer and streams JPEG frames with touch input. Tablet Mode renders its lightweight screens locally and requests live information from the computer. No tablet app, Android update or root is needed.

## Start and connect

1. On the computer, double-click **Start PhoneBox Lite.cmd**. The desktop needs Python 3.10+ and Node.js. First launch installs the desktop browser dependencies if missing. Keep the companion window open.
2. Open **http://127.0.0.1:8780/setup** on the computer. It shows the tablet address and a six-digit pairing code.
3. Connect both devices to the same home Wi-Fi. Open the displayed `http://...:8780/` address in the tablet's Browser and enter the code.
4. Rotate the HP tablet to landscape. The viewer fills the screen; the desktop adapts its render size to the browser viewport, including after rotation. Use **Full screen** if the old browser supports it, or its own full-screen option. Increase Android's screen timeout as needed.

The selected transport is **Wi-Fi**, following your preference after confirming that USB tethering is unavailable. A micro-USB cable can supply power, but is not the data connection. Android 4.2.2 does not offer the newer adb reverse tunnel.

To stop, click **Stop companion** on the computer's setup page, or press Ctrl+C in the companion window. Double-clicking the launcher while it is already running exits without starting another copy. Setup opens automatically only on the first run.

## Windows network setup on this PC

At setup time, this computer's Wi-Fi was marked **Public**, with Python blocked by Windows Firewall on Public networks. For your own trusted home Wi-Fi:

1. Open **Windows Settings → Network & internet → Wi-Fi → your connected network → Network profile type → Private**.
2. Allow Python on **Private** networks in **Windows Security → Firewall & network protection → Allow an app through firewall → Change settings**. If Windows prompts when starting the companion, allow Private networks there.
3. Reload the tablet address. Keep the firewall enabled. If it still fails, check guest-network device isolation and VPN settings.

The app does not change your network profile or firewall automatically. This browser-compatible connection uses unencrypted HTTP on your home network; do not forward port 8780 on the router.

## Everyday use

Automatic startup remains off, as requested. Double-click **Start PhoneBox Lite.cmd** once after starting the PC, leave it running, and open the bookmarked address on the tablet. Dependencies are installed only when missing. Pairing is remembered, so the setup page and code are not needed every time.

The default is the orange clock with cream digits, date, and controls that fade out. Tap to reveal navigation, then select a view. Desktop Mode supports horizontal swipes for switching screens and vertical swipes in lyrics. **Clock** opens the clock view with the available face picker. Desktop Mode includes nine faces and Tablet Mode includes Orange, Analog and Hub. Display controls are under **···** on the tablet. Desktop Home also has a display settings button for named themes, time format and control visibility delay.

On the PC setup page you can choose a photo or a slideshow for **Photos**, set the interval, adjust image position and dimming, and choose clock placement. Apply the settings after previewing the composition. An optional matching transparent foreground PNG puts the subject in front of the clock. Photos are kept on the PC and are never sent to an external service. Without a foreground cutout, the time overlays the photo normally. Automatic subject segmentation is not included.

## Included

| View | Functions |
| --- | --- |
| Home | Large clock/date; total CPU, memory, system-drive free space and network transfer rates; CPU history; current music; desktop app shortcuts |
| Clock | Nine desktop faces; Orange, Analog and Hub in Tablet Mode; time format and software night dimming |
| Music | Windows Now Playing metadata, playback controls when supported, progress, synchronized or plain lyrics, timing adjustment and return to live lyrics; sound stays on the desktop |
| Photos | Single photo or slideshow, depth overlay, position and clock controls |
| Apps | Twelve fixed desktop shortcuts |
| Focus | 25/50-minute focus and 5-minute break; pause/reset; deadline-based completion |
| Notes | A note saved on the desktop. Select Notes, use the viewer's **Keyboard** field, and tap **Send** to insert text |

Tap the bottom navigation or swipe left/right across the desktop-rendered tablet picture to change views. The Home shortcuts open Browser, Files, Calculator and Notepad. Apps adds ChatGPT, Antigravity, Gemini, Claude, YouTube, Elivate.in, Apple Music and Spotify. Only the fixed IDs are accepted.

Appearance and clock choices persist in each browser. The companion shares the active destination and timer between rendering modes while it is running. Timer and notes are persisted under `.local`. Editable note drafts are saved in browser storage and retried when the companion reconnects. There is no cloud sync.

## What runs where

The Windows companion reads PC metrics, reads and controls Windows media sessions, and launches the selected desktop apps. Desktop Mode uses a hidden Chromium instance to render JPEG frames. Configured capture intervals are approximately 340 ms during lyrics playback, 920 ms normally and 2.4 seconds for some idle screens. Actual delivery also depends on Wi-Fi and the hardware. Tablet Mode runs its clock, timer, notes, photos and lyrics in the tablet browser and pauses the desktop screenshot loop. It caches a limited number of lyrics and uses normal browser image caching. Desktop media, weather and PC metrics still depend on the companion, and a fixed offline storage capacity is not guaranteed.

This low frame rate suits a clock and dashboard, rather than video playback or smooth animation. Keep the computer awake. Windows media apps choose which metadata and controls they expose. Network rates exclude recognized virtual adapters and may differ from Task Manager with unusual adapters or VPNs. Unknown first readings appear as `--`.

This is an independent interface inspired by [Apple HomeView](https://www.apple.com/apple-homeview/), adapted to the agreed scope of desktop stats, clock, music and shortcuts, with focus/notes. It is not Apple's software or full feature set: Siri, FaceTime, iCloud personal content, Apple Intelligence, HomeKit Secure Video, facial recognition, Apple Home integrations and Apple hardware features are not implemented. No smart-home devices have been configured.

## Pairing and storage

Pairing codes expire after 15 minutes. Refresh `/setup` on the computer to renew an expired code. Paired browsers remember their key across companion restarts. To revoke all pairings, stop the companion, remove `.local/connection.json`, then start again. The `.local/display-profile` folder contains desktop notes, settings, focus state and the renderer's browser profile; keep it out of shared archives.

If the computer's Wi-Fi address changes, reopen setup to get the current address and restart the companion. Browser pairing storage is tied to that address. The client can still pair when browser storage is disabled, but will need to pair again after reloading.

The static viewer uses a limited ES5 subset and ordinary XMLHttpRequest/image APIs for the Android 4.2 browser. The modern dashboard scripts are served only to loopback clients. JPEG requests require a pairing cookie; input and control requests require the pairing key and validated data. Pairing is rate limited; foreign origins and unknown Host headers are refused. Setup and stopping are available only on the computer itself.

## Verification

Run `python -m unittest discover -s tests -v` for backend/native metric checks. Run `npm ci`, `npx playwright install chromium`, then `npm test` for the browser suite. Run `npm run test:isolated` for the simulated Tablet Mode checks, which use no real music, shortcuts or stored personal data. The tests exercise timer and view sharing, note draft recovery, lyrics changes, portrait layout, connection feedback and touch sizing. The actual tablet should still be checked for Browser-specific rendering and screen-awake behavior.

The earlier version was confirmed working by the user on the HP tablet; this revised layout still needs its final check there. Passing modern browser tests and ES5 parsing is evidence of compatibility choices, not a guarantee about HP's specific Browser firmware. The [Android 4.2 compatibility definition](https://source.android.com/docs/compatibility/4.2/android-4.2-cdd) documents the older WebKit platform. Windows media integration uses [Microsoft's system media session API](https://learn.microsoft.com/en-us/uwp/api/windows.media.control.globalsystemmediatransportcontrolssession).
