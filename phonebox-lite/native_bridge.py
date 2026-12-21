"""UDP discovery beacon and persistent TCP NDJSON delta push server for native Android clients."""
import base64
import hashlib
import hmac
import json
import os
import socket
import threading
import time
import urllib.parse


class NativeBridge:
    """Lightweight UDP discovery + persistent TCP JSON-delta server (zero external deps)."""

    def __init__(self, server, bind="0.0.0.0", stream_port=8781, local_addrs_fn=None):
        self.server = server
        self.bind = bind
        self.stream_port = int(stream_port)
        self.local_addrs_fn = local_addrs_fn or (lambda: [])
        self.stop_event = threading.Event()
        self.clients = {}
        self.clients_lock = threading.Lock()
        self.tcp_sock = None
        self.udp_sock = None
        self.threads = []
        self.usb_active = False
        self.usb_lock = threading.Lock()
        self._start_listeners()

    def _start_listeners(self):
        # TCP persistent NDJSON stream + command channel
        tcp = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        if os.name == "nt" and hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            tcp.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        else:
            tcp.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        tcp.bind((self.bind, self.stream_port))
        tcp.listen(8)
        tcp.settimeout(1.0)
        self.tcp_sock = tcp
        self.stream_port = tcp.getsockname()[1]

        # UDP auto-discovery responder on same port number (separate protocol)
        try:
            udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            udp.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            udp.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            udp.bind((self.bind, self.stream_port))
            udp.settimeout(1.0)
            self.udp_sock = udp
        except OSError:
            self.udp_sock = None

        t_tcp = threading.Thread(target=self._accept_loop, daemon=True)
        t_tcp.start()
        self.threads.append(t_tcp)

        if self.udp_sock is not None:
            t_udp = threading.Thread(target=self._udp_loop, daemon=True)
            t_udp.start()
            self.threads.append(t_udp)

    def active_count(self):
        with self.clients_lock:
            return len(self.clients)

    def _udp_loop(self):
        while not self.stop_event.is_set() and self.udp_sock is not None:
            try:
                data, addr = self.udp_sock.recvfrom(512)
            except socket.timeout:
                continue
            except OSError:
                break
            text = data.decode("utf-8", "ignore").strip()
            if text.startswith("PHONEBOX_DISCOVER"):
                reply = json.dumps({
                    "app": "phonebox-lite",
                    "host": socket.gethostname(),
                    "port": self.server.server_port,
                    "streamPort": self.stream_port,
                    "addresses": self.local_addrs_fn(),
                    "ver": "2.0",
                }, ensure_ascii=True).encode("utf-8")
                try:
                    self.udp_sock.sendto(reply, addr)
                except OSError:
                    pass

    def _accept_loop(self):
        while not self.stop_event.is_set() and self.tcp_sock is not None:
            try:
                conn, addr = self.tcp_sock.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            t = threading.Thread(target=self._handle_client, args=(conn, addr), daemon=True)
            t.start()

    def _send_line(self, conn, write_lock, payload):
        raw = (json.dumps(payload, ensure_ascii=True, allow_nan=False) + "\n").encode("utf-8")
        with write_lock:
            conn.sendall(raw)

    def _build_media(self, touch_media=True):
        if not self.server.media:
            return {"available": False}
        if touch_media or not hasattr(self.server.media, "peek_passive"):
            raw_m = self.server.media.snapshot()
        else:
            raw_m = self.server.media.peek_passive()
        if hasattr(self.server, "enrich_media"):
            return self.server.enrich_media(raw_m, strip_b64=True)
        m = dict(raw_m)
        art = m.pop("artwork", "")
        if isinstance(art, str) and art.startswith("data:image/"):
            m["artId"] = hashlib.sha256(
                (m.get("title", "") + "|" + m.get("artist", "") + "|" + art[:192]).encode("utf-8", "replace")
            ).hexdigest()[:12]
        return m

    def _build_hello(self):
        with self.server.state_lock:
            stats = dict(self.server.state) if self.server.state else None
        photo_meta = {
            layer: str(p.stat().st_mtime_ns) if p.is_file() else None
            for layer in ("background", "foreground")
            for p in [self.server.photo_dir / ("photo-" + layer)]
        }
        return {
            "type": "hello",
            "host": socket.gethostname(),
            "port": self.server.server_port,
            "streamPort": self.stream_port,
            "uiVersion": self.server.ui_version(),
            "stats": stats,
            "media": self._build_media(),
            "weather": self.server.current_weather(),
            "horoscope": self.server.peek_horoscope() if hasattr(self.server, "peek_horoscope") else None,
            "focus": self.server.read_focus(),
            "note": self.server.read_notes(),
            "productivity": self.server.read_productivity(),
            "settings": self.server.load_settings(),
            "album": self.server.list_album(),
            "photo": photo_meta,
            "photoOptions": self.server.photo_options(),
            "desktopRendererActive": bool(self.server.renderer and self.server.renderer.snapshot()),
            "ts": int(time.time() * 1000),
        }

    def _handle_client(self, conn, addr):
        conn.settimeout(12.0)
        write_lock = threading.Lock()
        client_ip = addr[0]
        client_meta = {"screen": "clock", "perf": "balanced", "ip": client_ip}
        authed = False
        registered = False
        try:
            f = conn.makefile("r", encoding="utf-8", errors="replace")
            # Step 1: authenticate or pair on first line
            line = f.readline(65536)
            if not line:
                return
            msg = json.loads(line)
            if not isinstance(msg, dict):
                return

            if msg.get("action") == "pair":
                code = str(msg.get("code", "")).strip()
                now = time.monotonic()
                with self.server.pair_lock:
                    attempts = [t for t in self.server.pair_attempts.get(client_ip, []) if now - t < 60]
                    self.server.pair_attempts[client_ip] = attempts
                    if len(attempts) >= 8:
                        self._send_line(conn, write_lock, {"type": "error", "error": "Too many attempts. Wait one minute."})
                        return
                    valid = (len(code) == 6 and code.isdigit() and now <= self.server.pin_expires
                             and hmac.compare_digest(code, self.server.pin))
                    if not valid:
                        attempts.append(now)
                        self._send_line(conn, write_lock, {"type": "error", "error": "Invalid or expired pairing code."})
                        return
                    self.server.pair_attempts.pop(client_ip, None)
                authed = True
                self._send_line(conn, write_lock, {
                    "type": "paired",
                    "key": self.server.token,
                    "host": socket.gethostname(),
                    "port": self.server.server_port,
                    "streamPort": self.stream_port,
                })
            else:
                supplied = str(msg.get("key", ""))
                if not hmac.compare_digest(supplied, self.server.token):
                    self._send_line(conn, write_lock, {"type": "auth_error", "error": "Invalid pairing key."})
                    return
                authed = True

            client_meta["screen"] = str(msg.get("screen", "clock"))[:24]
            client_meta["perf"] = str(msg.get("mode", "balanced"))[:16]
            with self.clients_lock:
                self.clients[id(conn)] = client_meta
                registered = True
            self.server.touch_client(is_frame=False, screen=client_meta["screen"], perf=client_meta["perf"])
            if msg.get("mode") in ("native", "tablet"):
                self.server.release_renderer()

            # Send initial hello state
            hello = self._build_hello()
            self._send_line(conn, write_lock, hello)

            last_stats_sig = json.dumps(hello.get("stats"), sort_keys=True) if hello.get("stats") else ""
            last_media_sig = self._media_sig(hello.get("media") or {})
            last_focus_sig = json.dumps(hello.get("focus"), sort_keys=True)
            last_note = hello.get("note") or ""
            last_hb = time.monotonic()
            last_stats_push = time.monotonic()

            stop_client = threading.Event()

            def reader():
                try:
                    for incoming in f:
                        if stop_client.is_set() or self.stop_event.is_set():
                            break
                        incoming = incoming.strip()
                        if not incoming:
                            continue
                        try:
                            cmd = json.loads(incoming)
                        except ValueError:
                            continue
                        if not isinstance(cmd, dict):
                            continue
                        self._dispatch_cmd(conn, write_lock, client_meta, cmd)
                except (OSError, ValueError):
                    pass
                finally:
                    stop_client.set()

            rt = threading.Thread(target=reader, daemon=True)
            rt.start()

            while not stop_client.is_set() and not self.stop_event.is_set():
                now = time.monotonic()
                screen = client_meta["screen"]
                perf = client_meta["perf"]
                self.server.touch_client(is_frame=False, screen=screen, perf=perf)

                # Only pin media worker active when displaying media-facing views (lets Clock/Photos sleep SMTC!)
                want_media = screen in ("music", "home", "modular", "robot", "apps")
                media_now = self._build_media(touch_media=want_media)
                m_sig = self._media_sig(media_now, detailed=(screen == "music"))
                if m_sig != last_media_sig:
                    last_media_sig = m_sig
                    self._send_line(conn, write_lock, {"type": "media", "media": media_now, "ts": int(time.time() * 1000)})

                # Stats delta interval: fast when visible on home/stats/diagnostics, slower when ambient
                stats_interval = 1.6 if screen in ("home", "modular", "stats", "diagnostics") else (10.0 if perf == "eco" else 5.0)
                if now - last_stats_push >= stats_interval:
                    last_stats_push = now
                    with self.server.state_lock:
                        st_now = dict(self.server.state) if self.server.state else None
                    if st_now:
                        s_cmp = dict(st_now)
                        s_cmp.pop("at", None)
                        s_sig = json.dumps(s_cmp, sort_keys=True)
                        if s_sig != last_stats_sig:
                            last_stats_sig = s_sig
                            self._send_line(conn, write_lock, {"type": "stats", "stats": st_now})

                focus_now = self.server.read_focus()
                f_sig = json.dumps(focus_now, sort_keys=True)
                if f_sig != last_focus_sig:
                    last_focus_sig = f_sig
                    self._send_line(conn, write_lock, {"type": "focus", "focus": focus_now})

                note_now = self.server.read_notes()
                if note_now != last_note:
                    last_note = note_now
                    self._send_line(conn, write_lock, {"type": "note", "text": note_now})

                if now - last_hb >= 12.0:
                    last_hb = now
                    self._send_line(conn, write_lock, {"type": "hb", "ts": int(time.time() * 1000)})

                poll_sleep = 0.45 if (screen == "music" or (media_now.get("status") == "Playing")) else 1.2
                stop_client.wait(poll_sleep)
        except (OSError, ValueError):
            pass
        finally:
            if registered:
                with self.clients_lock:
                    self.clients.pop(id(conn), None)
            try:
                conn.close()
            except OSError:
                pass

    def _media_sig(self, m, detailed=False):
        step = 1.0 if detailed else 2.5
        return json.dumps({
            "a": m.get("available"), "t": m.get("title"), "r": m.get("artist"),
            "al": m.get("album"), "s": m.get("status"), "src": m.get("source"), "v": m.get("volume"),
            "mu": m.get("muted"), "sh": m.get("shuffle"), "rp": m.get("repeat"),
            "art": m.get("artId"), "pos": round(float(m.get("position") or 0) / step) if m.get("status") == "Playing" else m.get("position"),
        }, sort_keys=True)

    def _dispatch_cmd(self, conn, write_lock, client_meta, cmd):
        kind = cmd.get("type")
        msg_id = cmd.get("id")
        if kind == "ping":
            self._send_line(conn, write_lock, {"type": "pong", "id": msg_id, "ts": int(time.time() * 1000)})
            return
        if kind == "status":
            if isinstance(cmd.get("screen"), str):
                client_meta["screen"] = cmd["screen"][:24]
            if isinstance(cmd.get("mode"), str):
                client_meta["perf"] = cmd["mode"][:16]
            self.server.touch_client(is_frame=False, screen=client_meta["screen"], perf=client_meta["perf"])
            return
        if kind == "hello":
            self._send_line(conn, write_lock, self._build_hello())
            return
        if kind == "control":
            data = cmd.get("data") or {}
            res = self._exec_control(data)
            self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "res": res})
            return
        if kind == "focus":
            try:
                saved = self.server.write_focus(cmd.get("data") or {})
                self._send_line(conn, write_lock, {"type": "focus", "focus": saved, "id": msg_id})
            except (ValueError, KeyError, OSError):
                self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "ok": False})
            return
        if kind == "notes":
            txt = str(cmd.get("text", ""))[:2000]
            self.server.write_notes(txt)
            self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "ok": True})
            return
        if kind == "view":
            v = cmd.get("view")
            if v in ("home", "clock", "photos", "music", "horoscope", "robot", "apps", "focus", "notes", "settings"):
                with self.server.view_lock:
                    self.server.display_view = v
                self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "ok": True})
            return
        if kind == "horoscope_sign":
            sign = str(cmd.get("sign", "")).strip().lower()
            if sign:
                self.server.save_settings({"horoscope": {"sign": sign}})
                horo = self.server.get_horoscope(sign) if hasattr(self.server, "get_horoscope") else None
                self._send_line(conn, write_lock, {"type": "horoscope", "id": msg_id, "horoscope": horo})
            return
        if kind == "fetch":
            res = self._exec_fetch(str(cmd.get("path", "")))
            res["type"] = "fetch_resp"
            res["id"] = msg_id
            self._send_line(conn, write_lock, res)
            return
        if kind == "productivity":
            data = cmd.get("data") or {}
            try:
                saved = self.server.write_productivity(data)
                self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "ok": True, "productivity": saved})
            except (ValueError, KeyError, OSError):
                self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "ok": False})
            return

    def _exec_fetch(self, path):
        if path.startswith("/api/lyrics"):
            if not self.server.media:
                return {"ok": True, "json": {"available": False, "reason": "Nothing playing."}}
            m = self.server.media.snapshot()
            title = m.get("title") or ""
            artist = m.get("artist") or ""
            album = m.get("album") or ""
            dur = float(m.get("duration") or 0)
            if not title or title == "Nothing playing":
                return {"ok": True, "json": {"available": False, "synced": [], "plain": "", "key": ""}}
            fn = getattr(self.server, "get_lyrics_cached", None)
            if fn:
                return {"ok": True, "json": fn(title, artist, album, dur)}
            return {"ok": True, "json": {"available": False, "synced": [], "plain": ""}}
        if path.startswith("/api/horoscope"):
            fn = getattr(self.server, "get_horoscope", None)
            if not fn:
                return {"ok": False}
            qs = urllib.parse.parse_qs(urllib.parse.urlsplit(path).query)
            sign = (qs.get("sign") or [None])[0]
            force = (qs.get("refresh") or ["0"])[0] == "1"
            return {"ok": True, "json": fn(sign, force=force)}
        if path == "/api/wallpapers":
            items = getattr(self.server, "wallpaper_catalog", [])
            return {"ok": True, "json": {"items": items, "album": self.server.list_album()}}
        if path == "/api/migrate/export":
            photo_meta = {
                layer: str(p.stat().st_mtime_ns) if p.is_file() else None
                for layer in ("background", "foreground")
                for p in [self.server.photo_dir / ("photo-" + layer)]
            }
            items = getattr(self.server, "wallpaper_catalog", [])
            return {"ok": True, "json": {
                "version": 2,
                "host": socket.gethostname(),
                "port": self.server.server_port,
                "streamPort": self.stream_port,
                "settings": self.server.load_settings(),
                "note": self.server.read_notes(),
                "productivity": self.server.read_productivity(),
                "focus": self.server.read_focus(),
                "photoOptions": self.server.photo_options(),
                "photo": photo_meta,
                "wallpapers": items,
                "album": self.server.list_album(),
                "weather": self.server.current_weather(),
            }}
        clean_path = path.split("?", 1)[0]
        if clean_path in ("/api/media/art", "/media/artwork"):
            if not self.server.media:
                return {"ok": False}
            m = self.server.media.snapshot()
            art = m.get("artwork") or ""
            if isinstance(art, str) and art.startswith("data:image/"):
                head, b64 = art.split(",", 1)
                return {"ok": True, "b64": b64, "mime": "image/png" if "png" in head else "image/jpeg"}
            fb_fn = getattr(self.server, "get_fallback_art_cached", None)
            fb = fb_fn(m.get("title", ""), m.get("artist", ""), m.get("album", ""), trigger_fetch=False) if fb_fn else None
            if fb:
                return {"ok": True, "b64": base64.b64encode(fb[0]).decode("ascii"), "mime": fb[1]}
            return {"ok": False}
        if path.startswith("/wallpapers/"):
            name = os.path.basename(urllib.parse.unquote(path[12:].split("?", 1)[0]))
            p = self.server.wallpaper_dir / name
            if p.is_file():
                raw = p.read_bytes()
                return {"ok": True, "b64": base64.b64encode(raw).decode("ascii")}
            return {"ok": False}
        if path.startswith("/photo/"):
            layer = path[7:].split("?", 1)[0]
            if layer in ("background", "foreground"):
                p = self.server.photo_dir / ("photo-" + layer)
                if p.is_file():
                    raw = p.read_bytes()
                    return {"ok": True, "b64": base64.b64encode(raw).decode("ascii")}
            return {"ok": False}
        if path.startswith("/album/"):
            name = os.path.basename(urllib.parse.unquote(path[7:].split("?", 1)[0]))
            p = self.server.album_dir / name
            if p.is_file():
                raw = p.read_bytes()
                return {"ok": True, "b64": base64.b64encode(raw).decode("ascii")}
            return {"ok": False}
        return {"ok": False}

    def connect_usb_once(self, host="127.0.0.1", port=8783):
        """Connect PC -> Android tablet ServerSocket forwarded via `adb forward tcp:8783 tcp:8783`."""
        try:
            conn = socket.create_connection((host, int(port)), timeout=2.5)
        except OSError as exc:
            return False, str(exc)
        t = threading.Thread(target=self._handle_client, args=(conn, (host, int(port))), daemon=True)
        t.start()
        return True, "Connected via ADB forward"

    def ensure_usb_watch(self, host="127.0.0.1", port=8783):
        with self.usb_lock:
            if self.usb_active:
                return
            self.usb_active = True

        def watch():
            try:
                while not self.stop_event.is_set() and self.usb_active:
                    with self.clients_lock:
                        has_usb = any(m.get("ip") == "127.0.0.1" for m in self.clients.values())
                    if not has_usb:
                        ok, _ = self.connect_usb_once(host, port)
                        if ok:
                            self.stop_event.wait(3.0)
                            continue
                    self.stop_event.wait(4.0)
            finally:
                with self.usb_lock:
                    self.usb_active = False

        threading.Thread(target=watch, daemon=True).start()

    def _exec_control(self, data):
        k = data.get("kind")
        if k == "media":
            act = data.get("action")
            if not self.server.media:
                return {"ok": False, "error": "Windows media is unavailable."}
            if act == "seek":
                pos = data.get("position")
                if not isinstance(pos, (int, float)) or pos < 0:
                    return {"ok": False, "error": "Invalid seek."}
                return self.server.media.call("seek", position=float(pos))
            if act in ("toggle", "next", "previous", "shuffle", "repeat"):
                return self.server.media.call(act)
            return {"ok": False, "error": "Unknown media action."}
        if k == "volume" and data.get("action") in ("up", "down", "mute"):
            return self.server.media.call("vol_" + data["action"]) if self.server.media else {"ok": False}
        if k == "shortcut":
            sc_id = data.get("id")
            custom_urls = self.server.load_settings().get("customShortcuts") or {}
            allowed = (
                "calculator", "notepad", "files", "browser", "chatgpt", "antigravity",
                "gemini", "claude", "youtube", "elivate", "applemusic", "spotify",
                "calendar", "github", "windows_settings", "screenshot",
                "show_desktop", "task_view", "lock_screen", "mic_mute", "media_mute",
            )
            if sc_id not in allowed and sc_id not in custom_urls:
                return {"ok": False, "error": "Unknown control."}
            try:
                from media import launch_shortcut
                launch_shortcut(sc_id, custom_urls=custom_urls)
                return {"ok": True}
            except (OSError, ValueError):
                return {"ok": False, "error": "Could not launch app."}
        return {"ok": False, "error": "Unknown control."}

    def close(self):
        self.stop_event.set()
        for s in (self.tcp_sock, self.udp_sock):
            if s is not None:
                try:
                    s.close()
                except OSError:
                    pass
