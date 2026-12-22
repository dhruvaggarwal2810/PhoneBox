"""Desktop Chromium renderer. The tablet receives JPEGs, never the dashboard code."""
import base64
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import threading
import time


class DesktopRenderer:
    def __init__(self, port, key, profile=None):
        self.frame = None
        self.frame_at = 0
        self.paused = False
        self.width = 1024
        self.height = 600
        self.error = "Starting the desktop display..."
        self.lock = threading.Lock()
        self.cond = threading.Condition(self.lock)
        self.next_id = 1
        self.last_ack = 0
        self.write_lock = threading.Lock()
        node = shutil.which("node")
        if not node:
            raise RuntimeError("Node.js is needed on the desktop for screen rendering.")
        self.process = subprocess.Popen(
            [node, str(Path(__file__).with_name("render-worker.js"))],
            cwd=Path(__file__).parent, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL, text=True, encoding="utf-8", bufsize=1,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        self.reader = threading.Thread(target=self.read, daemon=True)
        self.reader.start()
        default_profile = Path(os.environ.get("LOCALAPPDATA") or tempfile.gettempdir()) / "PhoneBoxLite" / "display-profile"
        self.send({"type": "start", "port": port, "key": key,
                   "profile": str(profile or default_profile)})

    def read(self):
        try:
            for line in self.process.stdout:
                if len(line) > 4_000_000:
                    continue
                message = json.loads(line)
                with self.lock:
                    kind = message.get("type")
                    if kind == "frame":
                        self.frame = base64.b64decode(message["jpeg"], validate=True)
                        self.frame_at = time.monotonic()
                        self.width = message.get("width", 1024)
                        self.height = message.get("height", 600)
                        self.error = None
                        ack = message.get("ack")
                        if isinstance(ack, int) and ack > self.last_ack:
                            self.last_ack = ack
                        self.cond.notify_all()
                    elif kind == "heartbeat":
                        self.frame_at = time.monotonic()
                        self.error = None
                    elif kind == "error":
                        self.error = message.get("message", "The desktop display stopped.")[:200]
                        self.cond.notify_all()
        except (OSError, ValueError, KeyError):
            pass
        finally:
            with self.lock:
                self.error = "Desktop renderer stopped. Restart PhoneBox Lite."
                self.cond.notify_all()

    def set_paused(self, paused):
        paused = bool(paused)
        if paused == self.paused:
            return True
        self.paused = paused
        return self.send({"type": "pause", "paused": paused})

    def snapshot(self):
        with self.lock:
            # Don't silently show an old screenshot as a live desktop connection.
            if not self.frame or time.monotonic() - self.frame_at > 15:
                return None
            return self.frame

    def send(self, message):
        with self.write_lock:
            try:
                self.process.stdin.write(json.dumps(message, ensure_ascii=True) + "\n")
                self.process.stdin.flush()
                return True
            except (OSError, ValueError):
                return False

    def send_and_wait(self, message, timeout=1.2):
        with self.lock:
            seq = self.next_id
            self.next_id += 1
        if not self.send(dict(message, id=seq)):
            return False
        deadline = time.monotonic() + timeout
        with self.cond:
            while self.last_ack < seq and self.process.poll() is None:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                self.cond.wait(remaining)
        return True

    def close(self):
        self.send({"type": "stop"})
        try:
            self.process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            if hasattr(subprocess, "CREATE_NO_WINDOW"):
                subprocess.run(["taskkill", "/PID", str(self.process.pid), "/T", "/F"],
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                               creationflags=subprocess.CREATE_NO_WINDOW)
            else:
                self.process.kill()
        for pipe in (self.process.stdin,):
            try:
                pipe.close()
            except (ValueError, OSError):
                pass
        self.reader.join(timeout=2)
        try:
            self.process.stdout.close()
        except (ValueError, OSError):
            pass
