"""Persistent Windows media-session reader and allow-listed desktop controls."""
import json
import os
from pathlib import Path
import queue
import subprocess
import threading
import time


class Media:
    def __init__(self):
        self.lock = threading.Lock()
        self.process = None
        self.closed = False
        self.state = {"available": False, "title": "", "artist": "", "status": "Stopped"}
        self.state_lock = threading.Lock()
        self.stop = threading.Event()
        self.wake = threading.Event()
        # Stay fully dormant until a media-facing screen or a control touches the worker.
        self.active_until = 0.0
        self.last_sig = ""
        self.seq = 0
        self.use_ps_fallback = False
        self.thread = threading.Thread(target=self.poll, daemon=True)
        self.thread.start()

    def start(self):
        output = queue.Queue(maxsize=4)
        exe = Path(__file__).with_name("music_agent.exe")
        ps_cmd = ["powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                  "-File", str(Path(__file__).with_name("music.ps1"))]
        process = None
        if not self.use_ps_fallback and exe.is_file():
            try:
                process = subprocess.Popen(
                    [str(exe)],
                    stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                    text=True, encoding="utf-8", bufsize=1,
                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            except OSError:
                self.use_ps_fallback = True
        if process is None:
            process = subprocess.Popen(
                ps_cmd,
                stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                text=True, encoding="utf-8", bufsize=1,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        def reader():
            try:
                for line in process.stdout:
                    try:
                        output.put_nowait(json.loads(line))
                    except (ValueError, queue.Full):
                        pass
            except (OSError, ValueError):
                pass
        threading.Thread(target=reader, daemon=True).start()
        self.process, self.output = process, output

    def call(self, action, **extra):
        with self.lock:
            if self.closed:
                return {"ok": False, "available": False}
            try:
                fresh = not self.process or self.process.poll() is not None
                if fresh:
                    self.start()
                payload = {"action": action}
                payload.update(extra)
                self.process.stdin.write(json.dumps(payload) + "\n")
                self.process.stdin.flush()
                res = self.output.get(timeout=18 if fresh else 6)
                if action != "state":
                    self.touch(6.0)
                return res
            except (OSError, ValueError, queue.Empty):
                self.kill()
                return {"ok": False, "available": False, "error": "Windows media session is unavailable."}

    def touch(self, seconds=18.0):
        self.active_until = max(self.active_until, time.monotonic() + seconds)
        self.wake.set()

    def suspend_if_idle(self):
        """Drop active media window and wake poll loop so dormant workers close cleanly."""
        self.active_until = 0.0
        self.wake.set()

    def poll(self):
        while not self.stop.is_set():
            now = time.monotonic()
            active_until = self.active_until
            idle_for = now - active_until
            if active_until <= 0.0 or idle_for > 12.0:
                if self.process is not None:
                    with self.lock:
                        active_until = self.active_until
                        if active_until <= 0.0 or (time.monotonic() - active_until) > 12.0:
                            self.kill()
                self.wake.wait(30.0)
                self.wake.clear()
                continue
            state = self.call("state")
            sig = "%s|%s|%s|%s|%s|%s" % (
                state.get("title", ""), state.get("artist", ""), state.get("status", ""),
                state.get("volume", ""), state.get("muted", ""), state.get("source", ""),
            )
            with self.state_lock:
                self.state = state
                if sig != self.last_sig:
                    self.last_sig = sig
                    self.seq += 1
            active = idle_for < 0
            playing = bool(state.get("available") and state.get("status") == "Playing")
            delay = 0.45 if (active and playing) else (1.8 if active else 4.0)
            self.wake.wait(delay)
            self.wake.clear()

    def peek_passive(self):
        with self.state_lock:
            snap = dict(self.state)
        return self._extrapolate(snap)

    def snapshot(self):
        self.touch()
        with self.state_lock:
            snap = dict(self.state)
        return self._extrapolate(snap)

    def _extrapolate(self, snap):
        if snap.get("available") and snap.get("status") == "Playing" and isinstance(snap.get("sampledAt"), (int, float)):
            pos = snap.get("position")
            dur = snap.get("duration")
            if isinstance(pos, (int, float)):
                delta = max(0.0, (time.time() * 1000.0 - snap["sampledAt"]) / 1000.0)
                if delta < 10.0:
                    pos = pos + delta
                    if isinstance(dur, (int, float)) and dur > 0:
                        pos = min(dur, pos)
                    snap["position"] = pos
        return snap

    def kill(self):
        if self.process:
            try:
                self.process.terminate()
                self.process.wait(timeout=2)
            except (OSError, subprocess.TimeoutExpired):
                try:
                    self.process.kill()
                    self.process.wait(timeout=2)
                except OSError:
                    pass
            try:
                self.process.stdin.close()
                self.process.stdout.close()
            except OSError:
                pass
            self.process = None

    def close(self):
        self.stop.set()
        self.wake.set()
        with self.lock:
            self.closed = True
            self.kill()
        self.thread.join(timeout=2)


SHORTCUTS = {"calculator": "calc.exe", "notepad": "notepad.exe", "files": "explorer.exe"}
SHORTCUT_URLS = {
    "browser": "https://www.google.com",
    "chatgpt": "https://chatgpt.com",
    "gemini": "https://gemini.google.com",
    "claude": "https://claude.ai",
    "youtube": "https://www.youtube.com",
    "elivate": "https://elivate.in",
    "calendar": "https://calendar.google.com",
    "github": "https://github.com/dhruvaggarwal2810",
}
SHORTCUT_APPS = {
    "applemusic": "shell:AppsFolder\\AppleInc.AppleMusicWin_nzyj5cx40ttqa!App",
    "antigravity": "shell:AppsFolder\\electron.app.Antigravity",
    "windows_settings": "ms-settings:",
    "screenshot": "ms-screenclip:",
}
SHORTCUT_MACROS = ("show_desktop", "task_view", "lock_screen", "mic_mute", "media_mute")


def _send_vk(vk_codes):
    import ctypes
    user32 = ctypes.WinDLL("user32", use_last_error=True)
    for vk in vk_codes:
        user32.keybd_event(vk, 0, 0, 0)
    for vk in reversed(vk_codes):
        user32.keybd_event(vk, 0, 2, 0)


def run_macro(identifier):
    if identifier == "show_desktop":
        _send_vk([0x5B, 0x44])  # Win+D
    elif identifier == "task_view":
        _send_vk([0x5B, 0x09])  # Win+Tab
    elif identifier == "lock_screen":
        import ctypes
        ctypes.WinDLL("user32", use_last_error=True).LockWorkStation()
    elif identifier == "mic_mute":
        _send_vk([0x5B, 0x12, 0x4B])  # Win+Alt+K (Windows global mic mute)
    elif identifier == "media_mute":
        _send_vk([0xAD])  # VK_VOLUME_MUTE
    else:
        raise ValueError("Unknown macro")


def open_apple_music(url):
    from urllib.parse import urlsplit
    raw = str(url or "").strip()
    if not raw or len(raw) > 300 or any(c.isspace() or c in ('"', "'", "<", ">") for c in raw):
        raise ValueError("Invalid Apple Music URL")
    parts = urlsplit(raw)
    if parts.scheme.lower() not in ("https", "musics") or parts.netloc.lower() not in ("music.apple.com", "embed.music.apple.com"):
        raise ValueError("Only music.apple.com links are allowed")
    target = "musics://" + parts.netloc + (parts.path or "/") + (("?" + parts.query) if parts.query else "")
    os.startfile(target)


def launch_shortcut(identifier, custom_urls=None):
    if isinstance(custom_urls, dict) and identifier in custom_urls:
        url = str(custom_urls[identifier] or "")
        if url.startswith("https://") or url.startswith("http://"):
            os.startfile(url)
            return
    if identifier in SHORTCUT_URLS:
        # Fixed allow-listed URLs; no arbitrary URL comes from the tablet.
        os.startfile(SHORTCUT_URLS[identifier])
    elif identifier in SHORTCUT_MACROS:
        run_macro(identifier)
    elif identifier == "antigravity":
        exe = Path(os.environ.get("LOCALAPPDATA", "")) / "Programs" / "antigravity" / "Antigravity.exe"
        if exe.is_file():
            subprocess.Popen([str(exe)], creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        else:
            subprocess.Popen(["explorer.exe", SHORTCUT_APPS["antigravity"]], creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    elif identifier == "spotify":
        exe = Path(os.environ.get("APPDATA", "")) / "Spotify" / "Spotify.exe"
        if exe.is_file():
            subprocess.Popen([str(exe)], creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        else:
            os.startfile("https://open.spotify.com")
    elif identifier in SHORTCUT_APPS:
        subprocess.Popen(["explorer.exe", SHORTCUT_APPS[identifier]], creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    elif identifier in SHORTCUTS:
        subprocess.Popen([SHORTCUTS[identifier]], creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    else:
        raise ValueError("Unknown shortcut")
