"""UDP discovery beacon and persistent TCP NDJSON delta push server for native Android clients."""
import base64
from concurrent.futures import ThreadPoolExecutor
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
        self.fetch_pool = ThreadPoolExecutor(max_workers=4, thread_name_prefix="pb-fetch")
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

    def snapshot_clients(self):
        with self.clients_lock:
            return [
                {
                    "screen": v.get("screen"),
                    "perf": v.get("perf"),
                    "ip": v.get("ip"),
                    "deviceId": v.get("deviceId"),
                }
                for v in self.clients.values()
            ]

    def _close_client_session(self, meta, reason="Device credentials revoked or rotated."):
        ev = meta.get("stop_event")
        conn = meta.get("conn")
        wlock = meta.get("write_lock")
        flock = meta.get("fetches_lock")
        fetches = meta.get("active_fetches")
        if flock and fetches is not None:
            with flock:
                for cev in fetches.values():
                    cev.set()
        if ev is not None:
            ev.set()
        if conn is not None and wlock is not None:
            try:
                conn.settimeout(0.4)
                self._send_line(conn, wlock, {"type": "auth_error", "error": reason})
            except OSError:
                pass
        if conn is not None:
            try:
                conn.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            try:
                conn.close()
            except OSError:
                pass

    def invalidate_device(self, device_id):
        if not device_id:
            return
        with self.clients_lock:
            targets = [m for m in self.clients.values() if m.get("deviceId") == device_id]
        for m in targets:
            self._close_client_session(m, reason="Device access revoked or key rotated.")

    def invalidate_all(self):
        with self.clients_lock:
            targets = list(self.clients.values())
        for m in targets:
            self._close_client_session(m, reason="Pairing keys rotated on PC.")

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

    def _build_hello(self, touch_media=False):
        with self.server.state_lock:
            stats = dict(self.server.state) if self.server.state else None
        photo_meta = {
            layer: str(p.stat().st_mtime_ns) if p.is_file() else None
            for layer in ("background", "foreground")
            for p in [self.server.photo_dir / ("photo-" + layer)]
        }
        revs = self.server.get_revisions() if hasattr(self.server, "get_revisions") else {"notes": 0, "productivity": 0, "focus": 0}
        return {
            "type": "hello",
            "host": socket.gethostname(),
            "port": self.server.server_port,
            "streamPort": self.stream_port,
            "uiVersion": self.server.ui_version(),
            "stats": stats,
            "media": self._build_media(touch_media=touch_media),
            "weather": self.server.current_weather(),
            "horoscope": self.server.peek_horoscope() if hasattr(self.server, "peek_horoscope") else None,
            "focus": self.server.read_focus(),
            "note": self.server.read_notes(),
            "productivity": self.server.read_productivity(),
            "revisions": revs,
            "settings": self.server.load_settings(),
            "album": self.server.list_album(),
            "photo": photo_meta,
            "photoOptions": self.server.photo_options(),
            "desktopRendererActive": bool(self.server.renderer and self.server.renderer.snapshot()),
            "ts": int(time.time() * 1000),
        }

    @staticmethod
    def _recv_json_line(conn, max_bytes=65536):
        """Read one newline-terminated UTF-8 line during bounded initial handshake."""
        buf = bytearray()
        while len(buf) <= max_bytes:
            chunk = conn.recv(4096)
            if not chunk:
                break
            buf.extend(chunk)
            nl = buf.find(b"\n")
            if nl >= 0:
                if nl > max_bytes:
                    raise ValueError("Handshake line too large")
                line_bytes = bytes(buf[:nl])
                rem = bytes(buf[nl + 1:])
                return line_bytes.decode("utf-8", "replace"), rem
        if len(buf) > max_bytes:
            raise ValueError("Handshake line too large")
        return bytes(buf).decode("utf-8", "replace"), b""

    def _handle_client(self, conn, addr):
        # Bounded 12s timeout applies ONLY to initial authentication / pairing handshake.
        conn.settimeout(12.0)
        write_lock = threading.Lock()
        client_ip = addr[0]
        client_meta = {"screen": "clock", "perf": "balanced", "ip": client_ip}
        registered = False
        stop_client = threading.Event()
        active_fetches = {}
        fetches_lock = threading.Lock()
        try:
            # Step 1: authenticate or pair on first line within bounded auth timeout
            line, leftover = self._recv_json_line(conn, max_bytes=65536)
            if not line:
                return
            msg = json.loads(line)
            if not isinstance(msg, dict):
                return

            auth_kind = "master"
            canon_did = ""
            cred_gen = 1

            if msg.get("action") == "pair":
                code = str(msg.get("code", "")).strip()
                now = time.monotonic()
                if not self.server.pairing_allowed(client_ip, now):
                    self._send_line(conn, write_lock, {"type": "error", "error": "Too many attempts. Wait one minute."})
                    return
                valid = (len(code) == 6 and code.isdigit() and now <= self.server.pin_expires
                         and hmac.compare_digest(code, self.server.pin))
                if not valid:
                    self.server.pairing_failed(client_ip, now)
                    self._send_line(conn, write_lock, {"type": "error", "error": "Invalid or expired pairing code."})
                    return
                self.server.pairing_succeeded(client_ip)
                issued = self.server.issue_device_key(msg.get("deviceId"), msg.get("deviceName")) if hasattr(self.server, "issue_device_key") else {"key": self.server.token, "deviceId": None, "credGen": 1}
                canon_did = issued.get("deviceId") or ""
                auth_kind = "device" if canon_did else "master"
                cred_gen = int(issued.get("credGen") or 1)
                self._send_line(conn, write_lock, {
                    "type": "paired",
                    "key": issued["key"],
                    "deviceId": issued.get("deviceId"),
                    "host": socket.gethostname(),
                    "port": self.server.server_port,
                    "streamPort": self.stream_port,
                })
            else:
                supplied = str(msg.get("key", ""))
                dev_id = str(msg.get("deviceId", ""))
                if hasattr(self.server, "authenticate_request"):
                    ok_key, auth_kind, canon_did, cred_gen = self.server.authenticate_request(supplied, device_id=dev_id)
                else:
                    ok_key = hmac.compare_digest(supplied, self.server.token)
                    auth_kind, canon_did, cred_gen = "master", dev_id, 1
                if not ok_key:
                    self._send_line(conn, write_lock, {"type": "auth_error", "error": "Invalid or revoked pairing key."})
                    return
                ts_s = str(msg.get("ts", ""))
                nonce_s = str(msg.get("nonce", ""))
                proof_s = str(msg.get("proof", ""))
                if hasattr(self.server, "verify_tcp_proof"):
                    ok_proof = self.server.verify_tcp_proof(
                        supplied, canon_did or dev_id, ts_s, nonce_s, proof_s, require_proof=(auth_kind == "device")
                    )
                    if not ok_proof:
                        self._send_line(conn, write_lock, {"type": "auth_error", "error": "Invalid or stale session signature."})
                        return
                elif proof_s:
                    canon = "tcp-v1|%s|%s|%s" % (dev_id, ts_s, nonce_s)
                    exp = hmac.new(supplied.encode("utf-8"), canon.encode("utf-8"), hashlib.sha256).hexdigest()
                    if not hmac.compare_digest(exp, proof_s.lower()):
                        self._send_line(conn, write_lock, {"type": "auth_error", "error": "Invalid session signature."})
                        return

            # Step 2: separate persistent stream liveness from bounded auth timeout.
            try:
                conn.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
            except OSError:
                pass
            conn.settimeout(30.0)

            client_meta["screen"] = str(msg.get("screen", "clock"))[:24]
            client_meta["perf"] = str(msg.get("mode", "balanced"))[:16]
            client_meta["deviceId"] = canon_did or str(msg.get("deviceId", ""))[:64]
            client_meta["authKind"] = auth_kind
            client_meta["credGen"] = cred_gen
            client_meta["conn"] = conn
            client_meta["write_lock"] = write_lock
            client_meta["stop_event"] = stop_client
            client_meta["active_fetches"] = active_fetches
            client_meta["fetches_lock"] = fetches_lock
            client_meta["last_rx_at"] = time.monotonic()

            with self.clients_lock:
                self.clients[id(conn)] = client_meta
                registered = True
            lease_id = "tcp:" + str(id(conn))
            self.server.touch_client(is_frame=False, screen=client_meta["screen"], perf=client_meta["perf"], client_id=lease_id)
            if hasattr(self.server, "reconcile_media_demand"):
                self.server.reconcile_media_demand()
            if msg.get("client") == "android-native" or msg.get("mode") in ("native", "tablet"):
                self.server.release_renderer()

            # Send initial hello state
            media_screen = client_meta["screen"] in ("music", "artists", "home", "modular", "robot", "apps")
            hello = self._build_hello(touch_media=media_screen)
            self._send_line(conn, write_lock, hello)

            last_stats_sig = json.dumps(hello.get("stats"), sort_keys=True) if hello.get("stats") else ""
            last_media_sig = self._media_sig(hello.get("media") or {})
            last_focus_sig = json.dumps(hello.get("focus"), sort_keys=True)
            last_note = hello.get("note") or ""
            last_prod_sig = json.dumps(hello.get("productivity"), sort_keys=True)
            last_revs = dict(hello.get("revisions") or {})
            last_photo_sig = json.dumps({"photo": hello.get("photo"), "album": hello.get("album")}, sort_keys=True)
            last_settings_sig = json.dumps(hello.get("settings"), sort_keys=True)
            last_hb = time.monotonic()
            last_stats_push = time.monotonic()
            last_change_seq = self.server.get_change_seq()

            def reader():
                buf = bytearray(leftover)
                max_frame = 65536
                try:
                    while not stop_client.is_set() and not self.stop_event.is_set():
                        while True:
                            nl = buf.find(b"\n")
                            if nl < 0:
                                break
                            raw_line = bytes(buf[:nl])
                            del buf[:nl + 1]
                            incoming = raw_line.decode("utf-8", "replace").strip()
                            if not incoming:
                                continue
                            client_meta["last_rx_at"] = time.monotonic()
                            if hasattr(self.server, "is_session_active") and not self.server.is_session_active(client_meta):
                                self._send_line(conn, write_lock, {"type": "auth_error", "error": "Device credentials revoked or rotated."})
                                return
                            try:
                                cmd = json.loads(incoming)
                            except ValueError:
                                continue
                            if isinstance(cmd, dict):
                                self._dispatch_cmd(conn, write_lock, client_meta, cmd)
                        try:
                            chunk = conn.recv(8192)
                        except socket.timeout:
                            # Idle read timeout never disconnects an active authenticated session.
                            if hasattr(self.server, "is_session_active") and not self.server.is_session_active(client_meta):
                                self._send_line(conn, write_lock, {"type": "auth_error", "error": "Device credentials revoked or rotated."})
                                break
                            continue
                        if not chunk:
                            break
                        buf.extend(chunk)
                        if len(buf) > max_frame and b"\n" not in buf:
                            break
                except (OSError, ValueError):
                    pass
                finally:
                    stop_client.set()
                    with fetches_lock:
                        for ev in active_fetches.values():
                            ev.set()

            rt = threading.Thread(target=reader, daemon=True)
            rt.start()

            while not stop_client.is_set() and not self.stop_event.is_set():
                if hasattr(self.server, "is_session_active") and not self.server.is_session_active(client_meta):
                    try:
                        self._send_line(conn, write_lock, {"type": "auth_error", "error": "Device credentials revoked or rotated."})
                    except OSError:
                        pass
                    break
                now = time.monotonic()
                if now - client_meta.get("last_rx_at", now) > 54.0:
                    break
                screen = client_meta["screen"]
                perf = client_meta["perf"]
                self.server.touch_client(is_frame=False, screen=screen, perf=perf, client_id=lease_id)

                # Only pin media worker active when displaying media-facing views (lets Clock/Photos/home_quiet sleep SMTC!)
                want_media = screen in ("music", "artists", "home", "modular", "robot", "apps")
                media_now = self._build_media(touch_media=want_media)
                m_sig = self._media_sig(media_now, detailed=(screen == "music"))
                if m_sig != last_media_sig:
                    last_media_sig = m_sig
                    self._send_line(conn, write_lock, {"type": "media", "media": media_now, "ts": int(time.time() * 1000)})

                # Stats delta interval: fast when visible on home/stats/diagnostics, slower when ambient
                stats_interval = 1.6 if screen in ("home", "home_quiet", "modular", "stats", "diagnostics") else (10.0 if perf == "eco" else 5.0)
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

                change_seq = self.server.get_change_seq()
                if change_seq != last_change_seq:
                    last_change_seq = change_seq
                    revs_now = self.server.get_revisions() if hasattr(self.server, "get_revisions") else {}
                    focus_now = self.server.read_focus()
                    f_sig = json.dumps(focus_now, sort_keys=True)
                    if f_sig != last_focus_sig or revs_now.get("focus", 0) != last_revs.get("focus", 0):
                        last_focus_sig = f_sig
                        self._send_line(conn, write_lock, {"type": "focus", "focus": focus_now, "revision": revs_now.get("focus", 0)})
                    note_now = self.server.read_notes()
                    if note_now != last_note or revs_now.get("notes", 0) != last_revs.get("notes", 0):
                        last_note = note_now
                        self._send_line(conn, write_lock, {"type": "note", "text": note_now, "revision": revs_now.get("notes", 0)})
                    prod_now = self.server.read_productivity()
                    p_sig = json.dumps(prod_now, sort_keys=True)
                    if p_sig != last_prod_sig or revs_now.get("productivity", 0) != last_revs.get("productivity", 0):
                        last_prod_sig = p_sig
                        self._send_line(conn, write_lock, {"type": "productivity", "productivity": prod_now, "revision": revs_now.get("productivity", 0)})
                    photo_now = {
                        layer: str(p.stat().st_mtime_ns) if p.is_file() else None
                        for layer in ("background", "foreground")
                        for p in [self.server.photo_dir / ("photo-" + layer)]
                    }
                    album_now = self.server.list_album()
                    ph_sig = json.dumps({"photo": photo_now, "album": album_now}, sort_keys=True)
                    if ph_sig != last_photo_sig:
                        last_photo_sig = ph_sig
                        self._send_line(conn, write_lock, {"type": "photo", "photo": photo_now, "album": album_now})
                    st_now_cfg = self.server.load_settings()
                    st_cfg_sig = json.dumps(st_now_cfg, sort_keys=True)
                    if st_cfg_sig != last_settings_sig:
                        last_settings_sig = st_cfg_sig
                        self._send_line(conn, write_lock, {"type": "settings", "settings": st_now_cfg, "photoOptions": self.server.photo_options()})
                    last_revs = dict(revs_now)

                if now - last_hb >= 12.0:
                    last_hb = now
                    self._send_line(conn, write_lock, {"type": "hb", "ts": int(time.time() * 1000)})

                poll_sleep = 5.0 if screen == "idle" else (0.45 if (screen == "music" or (media_now.get("status") == "Playing")) else 1.2)
                stop_client.wait(poll_sleep)
        except (OSError, ValueError):
            pass
        finally:
            stop_client.set()
            with fetches_lock:
                for ev in active_fetches.values():
                    ev.set()
                active_fetches.clear()
            if registered:
                with self.clients_lock:
                    self.clients.pop(id(conn), None)
            if hasattr(self.server, "release_client_lease"):
                self.server.release_client_lease("tcp:" + str(id(conn)))
            if hasattr(self.server, "reconcile_media_demand"):
                self.server.reconcile_media_demand()
            try:
                conn.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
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
        client_id = ("dev:" + client_meta["deviceId"]) if client_meta.get("deviceId") else ("tcp:" + str(client_meta.get("ip", "")))
        if kind == "hb_ack":
            return
        if kind == "ping":
            self._send_line(conn, write_lock, {"type": "pong", "id": msg_id, "ts": int(time.time() * 1000)})
            return
        if kind == "status":
            if isinstance(cmd.get("screen"), str):
                client_meta["screen"] = cmd["screen"][:24]
            if isinstance(cmd.get("mode"), str):
                client_meta["perf"] = cmd["mode"][:16]
            self.server.touch_client(is_frame=False, screen=client_meta["screen"], perf=client_meta["perf"], client_id="tcp:" + str(id(conn)))
            if hasattr(self.server, "reconcile_media_demand"):
                self.server.reconcile_media_demand()
            return
        if kind == "hello":
            media_screen = client_meta["screen"] in ("music", "artists", "home", "modular", "robot", "apps")
            self._send_line(conn, write_lock, self._build_hello(touch_media=media_screen))
            return
        if kind == "control":
            data = cmd.get("data") or {}
            res = self._exec_control(data)
            self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "res": res})
            return
        if kind == "focus":
            try:
                data = cmd.get("data") or {}
                mid = cmd.get("mutationId")
                base_rev = cmd.get("baseRevision")
                if hasattr(self.server, "apply_mutation"):
                    res = self.server.apply_mutation("focus", data, mutation_id=mid, base_revision=base_rev, client_id=client_id)
                    if mid is not None or base_rev is not None:
                        if res.get("conflict"):
                            self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "mutationId": res["mutationId"], "document": "focus", "ok": False, "conflict": True, "revision": res["revision"], "serverDocument": res.get("serverDocument")})
                        elif not res.get("ok"):
                            self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "mutationId": res.get("mutationId"), "document": "focus", "ok": False, "error": res.get("error", "Rejected")})
                        else:
                            self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "mutationId": res["mutationId"], "document": "focus", "ok": True, "revision": res["revision"], "focus": res["saved"], "idempotent": bool(res.get("idempotent"))})
                    else:
                        self._send_line(conn, write_lock, {"type": "focus", "focus": res["saved"], "revision": res["revision"], "id": msg_id})
                else:
                    saved = self.server.write_focus(data)
                    self._send_line(conn, write_lock, {"type": "focus", "focus": saved, "id": msg_id})
            except (ValueError, KeyError, OSError):
                self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "mutationId": cmd.get("mutationId"), "document": "focus", "ok": False})
            return
        if kind == "notes":
            txt = str(cmd.get("text", ""))[:2000]
            mid = cmd.get("mutationId")
            base_rev = cmd.get("baseRevision")
            try:
                if hasattr(self.server, "apply_mutation"):
                    res = self.server.apply_mutation("notes", {"text": txt}, mutation_id=mid, base_revision=base_rev, client_id=client_id)
                    if mid is not None or base_rev is not None:
                        self._send_line(conn, write_lock, {
                            "type": "ack", "id": msg_id, "mutationId": res["mutationId"],
                            "document": "notes", "ok": res["ok"], "conflict": res.get("conflict", False),
                            "revision": res["revision"], "serverDocument": res.get("serverDocument"),
                            "idempotent": bool(res.get("idempotent")),
                            "error": res.get("error"),
                        })
                    else:
                        self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "ok": True, "revision": res["revision"]})
                else:
                    self.server.write_notes(txt)
                    self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "ok": True})
            except (ValueError, KeyError, OSError):
                self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "mutationId": mid, "document": "notes", "ok": False})
            return
        if kind == "view":
            v = cmd.get("view")
            if v in ("home", "clock", "photos", "music", "artists", "horoscope", "robot", "apps", "focus", "notes", "weather", "settings"):
                with self.server.view_lock:
                    self.server.display_view = v
                self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "ok": True})
            return
        if kind == "apple_favorites":
            fn = getattr(self.server, "update_favorite_artists", None)
            res = fn(cmd.get("action"), cmd.get("name")) if fn else {"ok": False}
            self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "res": res})
            return
        if kind == "horoscope_sign":
            sign = str(cmd.get("sign", "")).strip().lower()
            if sign:
                self.server.save_settings({"horoscope": {"sign": sign}})
                horo = self.server.get_horoscope(sign) if hasattr(self.server, "get_horoscope") else None
                self._send_line(conn, write_lock, {"type": "horoscope", "id": msg_id, "horoscope": horo})
            return
        if kind == "fetch_cancel":
            cid = cmd.get("id")
            fetches_lock = client_meta.get("fetches_lock")
            active_fetches = client_meta.get("active_fetches")
            if fetches_lock and active_fetches is not None and cid in active_fetches:
                with fetches_lock:
                    ev = active_fetches.get(cid)
                    if ev:
                        ev.set()
            return
        if kind == "fetch":
            path = str(cmd.get("path", ""))
            if cmd.get("chunked") and self._is_binary_fetch_path(path) and msg_id is not None:
                offset = int(cmd.get("offset") or 0)
                chunk_size = int(cmd.get("chunkSize") or 49152)
                cancel_ev = threading.Event()
                fetches_lock = client_meta.get("fetches_lock")
                active_fetches = client_meta.get("active_fetches")
                if fetches_lock and active_fetches is not None:
                    with fetches_lock:
                        if len(active_fetches) >= 3:
                            self._send_line(conn, write_lock, {"type": "fetch_end", "id": msg_id, "ok": False, "error": "Too many concurrent transfers"})
                            return
                        active_fetches[msg_id] = cancel_ev
                threading.Thread(
                    target=self._run_chunked_fetch,
                    args=(conn, write_lock, msg_id, path, offset, chunk_size, cancel_ev, fetches_lock, active_fetches, client_meta),
                    daemon=True,
                ).start()
                return
            def _bg_fetch():
                try:
                    res = self._exec_fetch(path)
                except Exception:
                    res = {"ok": False}
                res["type"] = "fetch_resp"
                res["id"] = msg_id
                try:
                    self._send_line(conn, write_lock, res)
                except OSError:
                    pass
            if not self.stop_event.is_set():
                try:
                    self.fetch_pool.submit(_bg_fetch)
                except RuntimeError:
                    pass
            return
        if kind == "productivity":
            data = cmd.get("data") or {}
            try:
                mid = cmd.get("mutationId")
                base_rev = cmd.get("baseRevision")
                if hasattr(self.server, "apply_mutation"):
                    res = self.server.apply_mutation("productivity", data, mutation_id=mid, base_revision=base_rev, client_id=client_id)
                    if mid is not None or base_rev is not None:
                        if res.get("conflict"):
                            self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "mutationId": res["mutationId"], "document": "productivity", "ok": False, "conflict": True, "revision": res["revision"], "serverDocument": res.get("serverDocument")})
                        elif not res.get("ok"):
                            self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "mutationId": res.get("mutationId"), "document": "productivity", "ok": False, "error": res.get("error", "Rejected")})
                        else:
                            self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "mutationId": res["mutationId"], "document": "productivity", "ok": True, "revision": res["revision"], "productivity": res["saved"], "idempotent": bool(res.get("idempotent"))})
                    else:
                        self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "ok": True, "revision": res["revision"], "productivity": res["saved"]})
                else:
                    saved = self.server.write_productivity(data)
                    self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "ok": True, "productivity": saved})
            except (ValueError, KeyError, OSError):
                self._send_line(conn, write_lock, {"type": "ack", "id": msg_id, "mutationId": cmd.get("mutationId"), "document": "productivity", "ok": False})
            return

    @staticmethod
    def _is_binary_fetch_path(path):
        clean_path = path.split("?", 1)[0]
        return (
            clean_path in ("/api/media/art", "/api/apple/art", "/media/artwork", "/wallpaper/background", "/wallpaper/foreground")
            or path.startswith("/wallpapers/")
            or path.startswith("/photo/")
            or path.startswith("/album/")
        )

    def _resolve_binary_source(self, path):
        clean_path = path.split("?", 1)[0]
        if clean_path == "/api/apple/art":
            qs = urllib.parse.parse_qs(urllib.parse.urlsplit(path).query)
            img_u = urllib.parse.unquote((qs.get("u") or [""])[0])
            art_fn = getattr(self.server, "get_apple_art_bytes", None)
            res = art_fn(img_u) if art_fn else None
            if res:
                return None, res[0], res[1]
            return None, None, None
        if clean_path in ("/api/media/art", "/media/artwork"):
            if not self.server.media:
                return None, None, None
            m = self.server.media.snapshot()
            art = m.get("artwork") or ""
            if isinstance(art, str) and art.startswith("data:image/"):
                head, b64 = art.split(",", 1)
                raw = base64.b64decode(b64)
                return None, raw, ("image/png" if "png" in head else "image/jpeg")
            fb_fn = getattr(self.server, "get_fallback_art_cached", None)
            fb = fb_fn(m.get("title", ""), m.get("artist", ""), m.get("album", ""), trigger_fetch=False) if fb_fn else None
            if fb:
                return None, fb[0], fb[1]
            return None, None, None
        if path.startswith("/wallpapers/"):
            name = os.path.basename(urllib.parse.unquote(path[12:].split("?", 1)[0]))
            p = self.server.wallpaper_dir / name
            if p.is_file():
                return p, None, ("image/png" if name.endswith(".png") else "image/jpeg")
            return None, None, None
        if path.startswith("/photo/") or clean_path in ("/wallpaper/background", "/wallpaper/foreground"):
            layer = clean_path.rsplit("/", 1)[1]
            if layer in ("background", "foreground"):
                p = self.server.photo_dir / ("photo-" + layer)
                if p.is_file():
                    return p, None, ("image/png" if layer == "foreground" else "image/jpeg")
            return None, None, None
        if path.startswith("/album/"):
            name = os.path.basename(urllib.parse.unquote(path[7:].split("?", 1)[0]))
            p = self.server.album_dir / name
            if p.is_file():
                return p, None, ("image/png" if name.endswith(".png") else "image/jpeg")
            return None, None, None
        return None, None, None

    def _run_chunked_fetch(self, conn, write_lock, msg_id, path, offset, chunk_size, cancel_ev, fetches_lock, active_fetches, client_meta=None):
        try:
            chunk_size = max(4096, min(65536, int(chunk_size)))
            file_path, mem_bytes, mime = self._resolve_binary_source(path)
            if file_path is None and mem_bytes is None:
                self._send_line(conn, write_lock, {"type": "fetch_end", "id": msg_id, "ok": False, "error": "Not found"})
                return
            if file_path is not None:
                total_size = file_path.stat().st_size
                if total_size <= 0 or total_size > 16 * 1024 * 1024:
                    self._send_line(conn, write_lock, {"type": "fetch_end", "id": msg_id, "ok": False, "error": "Invalid size"})
                    return
                h = hashlib.sha256()
                with open(file_path, "rb") as fh:
                    while True:
                        blk = fh.read(65536)
                        if not blk:
                            break
                        h.update(blk)
                sha256 = h.hexdigest()
            else:
                total_size = len(mem_bytes)
                if total_size <= 0 or total_size > 16 * 1024 * 1024:
                    self._send_line(conn, write_lock, {"type": "fetch_end", "id": msg_id, "ok": False, "error": "Invalid size"})
                    return
                sha256 = hashlib.sha256(mem_bytes).hexdigest()

            start_off = max(0, min(total_size, int(offset)))
            content_id = sha256[:16]
            self._send_line(conn, write_lock, {
                "type": "fetch_begin",
                "id": msg_id,
                "path": path,
                "contentId": content_id,
                "totalSize": total_size,
                "sha256": sha256,
                "mime": mime or "application/octet-stream",
                "chunkSize": chunk_size,
                "offset": start_off,
            })

            cur_off = start_off
            if file_path is not None:
                with open(file_path, "rb") as fh:
                    fh.seek(start_off)
                    while cur_off < total_size:
                        if cancel_ev.is_set() or self.stop_event.is_set() or (client_meta and hasattr(self.server, "is_session_active") and not self.server.is_session_active(client_meta)):
                            self._send_line(conn, write_lock, {"type": "fetch_end", "id": msg_id, "ok": False, "cancelled": True})
                            return
                        blk = fh.read(chunk_size)
                        if not blk:
                            break
                        self._send_line(conn, write_lock, {
                            "type": "fetch_chunk",
                            "id": msg_id,
                            "offset": cur_off,
                            "size": len(blk),
                            "b64": base64.b64encode(blk).decode("ascii"),
                        })
                        cur_off += len(blk)
            else:
                while cur_off < total_size:
                    if cancel_ev.is_set() or self.stop_event.is_set() or (client_meta and hasattr(self.server, "is_session_active") and not self.server.is_session_active(client_meta)):
                        self._send_line(conn, write_lock, {"type": "fetch_end", "id": msg_id, "ok": False, "cancelled": True})
                        return
                    blk = mem_bytes[cur_off:cur_off + chunk_size]
                    self._send_line(conn, write_lock, {
                        "type": "fetch_chunk",
                        "id": msg_id,
                        "offset": cur_off,
                        "size": len(blk),
                        "b64": base64.b64encode(blk).decode("ascii"),
                    })
                    cur_off += len(blk)

            self._send_line(conn, write_lock, {
                "type": "fetch_end",
                "id": msg_id,
                "ok": True,
                "contentId": content_id,
                "sha256": sha256,
                "totalSize": total_size,
            })
        except (OSError, ValueError):
            try:
                self._send_line(conn, write_lock, {"type": "fetch_end", "id": msg_id, "ok": False, "error": "Transfer failed"})
            except OSError:
                pass
        finally:
            if fetches_lock and active_fetches is not None:
                with fetches_lock:
                    active_fetches.pop(msg_id, None)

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
                "revisions": self.server.get_revisions() if hasattr(self.server, "get_revisions") else {"notes": 0, "productivity": 0, "focus": 0},
                "weather": self.server.current_weather(),
            }}
        if path.startswith("/api/apple/library"):
            fn = getattr(self.server, "get_apple_library", None)
            if not fn:
                return {"ok": False}
            qs = urllib.parse.parse_qs(urllib.parse.urlsplit(path).query)
            force = (qs.get("refresh") or ["0"])[0] == "1"
            return {"ok": True, "json": fn(force=force)}
        if path.startswith("/api/apple/album"):
            fn = getattr(self.server, "get_apple_album_tracks", None)
            if not fn:
                return {"ok": False}
            qs = urllib.parse.parse_qs(urllib.parse.urlsplit(path).query)
            cid = (qs.get("id") or [""])[0]
            force = (qs.get("refresh") or ["0"])[0] == "1"
            return {"ok": True, "json": fn(cid, force=force)}
        if path.startswith("/api/apple/search"):
            fn = getattr(self.server, "search_apple_catalog", None)
            if not fn:
                return {"ok": False}
            qs = urllib.parse.parse_qs(urllib.parse.urlsplit(path).query)
            return {"ok": True, "json": fn((qs.get("q") or [""])[0])}
        clean_path = path.split("?", 1)[0]
        if clean_path == "/api/apple/art":
            qs = urllib.parse.parse_qs(urllib.parse.urlsplit(path).query)
            img_u = urllib.parse.unquote((qs.get("u") or [""])[0])
            art_fn = getattr(self.server, "get_apple_art_bytes", None)
            res = art_fn(img_u) if art_fn else None
            if res:
                return {"ok": True, "b64": base64.b64encode(res[0]).decode("ascii"), "mime": res[1]}
            return {"ok": False}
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
        if path.startswith("/photo/") or clean_path in ("/wallpaper/background", "/wallpaper/foreground"):
            layer = clean_path.rsplit("/", 1)[1]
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
        if k == "apple_music":
            if data.get("action") != "open":
                return {"ok": False, "error": "Unknown Apple Music action."}
            try:
                from media import open_apple_music
                open_apple_music(data.get("url"))
                return {"ok": True}
            except (OSError, ValueError):
                return {"ok": False, "error": "Invalid Apple Music link."}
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
        with self.clients_lock:
            active = list(self.clients.values())
        for m in active:
            self._close_client_session(m, reason="Companion shutting down.")
        for s in (self.tcp_sock, self.udp_sock):
            if s is not None:
                try:
                    s.close()
                except OSError:
                    pass
