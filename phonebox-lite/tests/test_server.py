import http.client
import json
from pathlib import Path
import socket
import subprocess
import sys
import threading
import time
import unittest
import unittest.mock
import tempfile
import base64

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from server import DashboardServer, WindowsStats, clean_track_query, parse_lrc
from media import Media, SHORTCUT_URLS
from native_bridge import NativeBridge


class DashboardTests(unittest.TestCase):
    def setUp(self):
        self.server = DashboardServer(("127.0.0.1", 0), "a" * 64)
        self.port = self.server.server_port
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(2)

    def request(self, path, method="GET", body=None, headers=None):
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=3)
        connection.request(method, path, body=body, headers=headers or {})
        response = connection.getresponse()
        status, data, result_headers = response.status, response.read(), dict(response.getheaders())
        connection.close()
        return status, data, result_headers

    def pair(self, code):
        return self.request("/api/pair", "POST", json.dumps({"code": code}), {"Content-Type": "application/json"})

    def test_static_page_and_only_explicit_assets_are_served(self):
        self.assertEqual(self.request("/")[0], 200)
        self.assertEqual(self.request("/viewer.js")[2]["Content-Type"], "text/javascript; charset=utf-8")
        for path in ("/../server.py", "/server.py", "/.local/connection.json", "/%2e%2e/server.py"):
            self.assertEqual(self.request(path)[0], 404)

    def test_pairing_grants_read_access_and_wrong_key_is_rejected(self):
        self.server.state = {"at": int(time.time() * 1000), "cpu": 27}
        self.assertEqual(self.request("/api/state")[0], 401)
        self.assertEqual(self.pair("abcdef")[0], 403)
        status, raw, _ = self.pair(self.server.pin)
        self.assertEqual(status, 200)
        key = json.loads(raw)["key"]
        status, raw, headers = self.request("/api/state", headers={"X-PhoneBox-Key": key})
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(raw)["cpu"], 27)
        self.assertGreaterEqual(json.loads(raw)["ageMs"], 0)
        self.assertEqual(headers["Cache-Control"], "no-store")
        self.assertEqual(self.request("/api/state", headers={"X-PhoneBox-Key": "bad"})[0], 401)

    def test_pairing_expires_and_attempts_are_limited(self):
        self.server.pin_expires = time.monotonic() - 1
        self.assertEqual(self.pair(self.server.pin)[0], 410)
        for _ in range(7):
            self.pair("abcdef")
        self.assertEqual(self.pair(self.server.pin)[0], 429)

    def test_pairing_attempt_state_is_shared_safely_across_transports(self):
        now = time.monotonic()
        self.assertTrue(self.server.pairing_allowed("127.0.0.1", now))
        self.server.pairing_failed("127.0.0.1", now)
        # Regression: native pairing previously stored a list while HTTP unpacked a tuple.
        self.assertEqual(self.pair("abcdef")[0], 403)
        self.assertEqual(len(self.server.pair_attempts["127.0.0.1"]), 2)

    def test_core_capabilities_and_snapshot_contract(self):
        key_headers = {"X-PhoneBox-Key": "a" * 64}
        # Localhost is intentionally trusted for the desktop controller/setup path.
        self.assertEqual(self.request("/api/core/v1/capabilities")[0], 200)
        st, raw, _ = self.request("/api/core/v1/capabilities", headers=key_headers)
        caps = json.loads(raw)
        self.assertEqual((st, caps["apiVersion"], caps["minAndroidApi"]), (200, 1, 17))
        self.assertEqual(caps["resourcePolicy"]["mediaWorker"], "media-screens-only")
        with tempfile.TemporaryDirectory() as folder:
            self.server.photo_dir = Path(folder)
            self.server.notes_file = Path(folder) / "notes.json"
            self.server.productivity_file = Path(folder) / "productivity.json"
            self.server.focus_file = Path(folder) / "focus.json"
            self.server.settings_file = Path(folder) / "settings.json"
            self.server.write_notes("offline-safe note")
            st, raw, _ = self.request("/api/core/v1/snapshot", headers=key_headers)
            snap = json.loads(raw)
            self.assertEqual(st, 200)
            self.assertTrue(snap["offlineSafe"])
            self.assertEqual(snap["documents"]["notes"]["text"], "offline-safe note")
            self.assertGreaterEqual(snap["changeSeq"], 1)

    def test_host_rebinding_and_foreign_origin_are_refused(self):
        for headers in ({"Host": "evil.example:%s" % self.port}, {"Origin": "https://evil.example"},
                        {"Sec-Fetch-Site": "cross-site"}):
            self.assertEqual(self.request("/", headers=headers)[0], 403)

    def test_bad_json_and_non_object_pairing_do_not_crash(self):
        for raw in ("{", "[]", '"hello"', '{"code":123456}', '{"code":"12"}'):
            self.assertEqual(self.request("/api/pair", "POST", raw, {"Content-Type": "application/json"})[0], 400)

    def test_unavailable_metrics_are_explicit(self):
        status, raw, _ = self.request("/api/state", headers={"X-PhoneBox-Key": "a" * 64})
        self.assertEqual(status, 503)
        self.assertIn("error", json.loads(raw))

    def test_shared_timer_and_view(self):
        headers = {"Content-Type": "application/json", "X-PhoneBox-Key": "a" * 64}
        with tempfile.TemporaryDirectory() as folder:
            self.server.photo_dir = Path(folder)
            self.server.focus_file = self.server.photo_dir / "focus.json"
            value = {"duration": 300, "left": 240, "end": 0, "updated": 2000}
            self.assertEqual(self.request("/api/focus")[0], 401)
            self.assertEqual(self.request("/api/focus", "POST", json.dumps(value), headers)[0], 200)
            self.assertEqual(json.loads(self.request("/api/focus", headers=headers)[1])["focus"], value)
            older = dict(value, updated=1000, left=100)
            self.request("/api/focus", "POST", json.dumps(older), headers)
            self.assertEqual(self.server.read_focus(), value)
            invalid = dict(value, duration=-1)
            self.assertEqual(self.request("/api/focus", "POST", json.dumps(invalid), headers)[0], 400)
            self.assertEqual(self.request("/api/view", "POST", '{"view":"music"}', headers)[0], 200)
            self.assertEqual(self.server.display_view, "music")
            self.assertEqual(self.request("/api/view", "POST", '{"view":"invalid"}', headers)[0], 400)

    def test_photo_preferences_and_layers_are_preserved(self):
        with tempfile.TemporaryDirectory() as folder:
            self.server.photo_dir = Path(folder)
            self.server.settings_file = Path(folder) / "settings.json"
            self.server.save_settings({"city": "Example city"})
            background = Path(folder) / "photo-background"
            foreground = Path(folder) / "photo-foreground"
            background.write_bytes(b"background fixture")
            foreground.write_bytes(b"foreground fixture")
            headers = {"Content-Type": "application/json"}
            options = {"mode":"slideshow", "interval":45, "x":25, "y":70, "clock":"center", "shade":30}
            status, _, _ = self.request("/api/local/photo-options", "POST", json.dumps(options), headers)
            self.assertEqual(status, 200)
            self.assertEqual(json.loads(self.request("/api/local/photo-options")[1]), options)
            self.assertEqual(self.server.load_settings()["city"], "Example city")
            self.assertEqual(background.read_bytes(), b"background fixture")
            self.assertEqual(foreground.read_bytes(), b"foreground fixture")
            invalid = dict(options, interval=0)
            self.assertEqual(self.request("/api/local/photo-options", "POST", json.dumps(invalid), headers)[0], 400)
            self.assertEqual(self.server.photo_options(), options)
            self.assertEqual(self.request("/api/local/photo/clear-foreground", "POST", "{}", headers)[0], 200)
            self.assertTrue(background.exists())
            self.assertFalse(foreground.exists())

    def test_screen_frames_need_pairing_and_inputs_are_validated(self):
        self.assertEqual(self.request("/screen/frame.jpg")[0], 401)
        headers = {"Content-Type": "application/json", "X-PhoneBox-Key": "a" * 64}
        status, _, response_headers = self.request("/screen/session", "POST", "{}", headers)
        self.assertEqual(status, 200)
        self.assertIn("HttpOnly", response_headers["Set-Cookie"])
        self.assertEqual(self.request("/screen/frame.jpg", headers={"Cookie": "pbl-screen=" + "a" * 64})[0], 503)
        for payload in ({"type": "tap", "x": -1, "y": 20}, {"type": "tap", "x": True, "y": 20},
                        {"type": "tap", "x": 1024, "y": 20}, {"type": "key", "key": "F12"},
                        {"type": "evaluate", "code": "bad"}, {"type": "swipe", "direction": "diagonal"}):
            self.assertEqual(self.request("/screen/input", "POST", json.dumps(payload), headers)[0], 400)
        for valid_payload in ('{"type":"tap","x":10,"y":10}', '{"type":"swipe","direction":"up"}'):
            self.assertEqual(self.request("/screen/input", "POST", valid_payload, headers)[0], 503)

    def test_desktop_controls_require_key_and_allow_list(self):
        headers = {"Content-Type": "application/json"}
        self.assertEqual(self.request("/api/control", "POST", '{"kind":"shortcut","id":"calculator"}', headers)[0], 401)
        headers["X-PhoneBox-Key"] = "a" * 64
        for payload in ({"kind": "shortcut", "id": "cmd.exe"}, {"kind": "media", "action": "execute"}):
            self.assertEqual(self.request("/api/control", "POST", json.dumps(payload), headers)[0], 400)

    def test_local_photo_upload_is_bounded_and_background_replaces_old_cutout(self):
        png = base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aPrsAAAAASUVORK5CYII=')
        with tempfile.TemporaryDirectory() as folder:
            self.server.photo_dir = Path(folder)
            self.assertEqual(self.request('/api/local/photo/background', 'POST', b'<svg></svg>')[0], 400)
            self.assertEqual(self.request('/api/local/photo/background', 'POST', png)[0], 200)
            self.assertEqual(self.request('/api/local/photo/foreground', 'POST', png)[0], 200)
            self.assertEqual(self.request('/wallpaper/foreground')[0], 200)
            self.assertEqual(self.request('/api/local/photo/background', 'POST', png)[0], 200)
            self.assertEqual(self.request('/wallpaper/foreground')[0], 404)
            self.assertEqual(self.request('/wallpaper/background')[1], png)

    def test_lyrics_endpoint_requires_key_and_parses_lrc(self):
        self.assertEqual(self.request("/api/lyrics")[0], 401)
        status, raw, _ = self.request("/api/lyrics", headers={"X-PhoneBox-Key": "a" * 64})
        self.assertEqual(status, 200)
        self.assertFalse(json.loads(raw)["available"])
        self.assertEqual(clean_track_query("The Weeknd - Open Hearts (Official Video)", "TheWeekndVEVO"), ("Open Hearts", "The Weeknd"))
        lines = parse_lrc("[00:16.12] I can hear the wind blow\n[00:23.76] Even through the window\n")
        self.assertEqual(lines, [{"time": 16.12, "text": "I can hear the wind blow"}, {"time": 23.76, "text": "Even through the window"}])
        multi = parse_lrc("[offset:500]\n[00:10:00][01:00.00] Chorus line\n[00:20.00]<00:20.00>Hi <00:20.50>world\n")
        self.assertEqual([round(x["time"], 2) for x in multi], [10.5, 20.5, 60.5])
        self.assertEqual(multi[1]["text"], "Hi world")
        self.assertEqual(len(multi[1]["words"]), 2)

    def test_disk_notes_album_lite_and_volume_allow_list(self):
        png = base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aPrsAAAAASUVORK5CYII=')
        headers = {"Content-Type": "application/json", "X-PhoneBox-Key": "a" * 64}
        with tempfile.TemporaryDirectory() as folder:
            self.server.photo_dir = Path(folder)
            self.server.album_dir = Path(folder) / "album"
            self.server.notes_file = Path(folder) / "notes.json"
            self.assertEqual(self.request("/api/notes")[0], 401)
            self.assertEqual(self.request("/api/notes", "POST", json.dumps({"text": "Buy coffee"}), headers)[0], 200)
            st, raw, _ = self.request("/api/notes", headers={"X-PhoneBox-Key": "a" * 64})
            self.assertEqual((st, json.loads(raw)["text"]), (200, "Buy coffee"))
            self.assertEqual(self.request("/api/local/album", "POST", png)[0], 200)
            st, raw, _ = self.request("/api/lite", headers={"X-PhoneBox-Key": "a" * 64})
            self.assertEqual(st, 200)
            lite = json.loads(raw)
            self.assertEqual(lite["note"], "Buy coffee")
            self.assertEqual(len(lite["album"]), 1)
            st, img, hdrs = self.request(lite["album"][0], headers={"X-PhoneBox-Key": "a" * 64})
            self.assertEqual((st, img), (200, png))
            self.assertIn("immutable", hdrs["Cache-Control"])
            self.assertEqual(self.request("/api/control", "POST", json.dumps({"kind": "volume", "action": "bad"}), headers)[0], 400)
            self.assertEqual(self.request("/screen/mode", "POST", json.dumps({"mode": "invalid"}), headers)[0], 400)
            self.assertEqual(self.request("/screen/mode", "POST", json.dumps({"mode": "tablet"}), headers)[0], 200)

    def test_settings_migration_reset_wallpapers_manifest_and_productivity(self):
        headers = {"Content-Type": "application/json", "X-PhoneBox-Key": "a" * 64}
        with tempfile.TemporaryDirectory() as folder:
            self.server.photo_dir = Path(folder)
            self.server.settings_file = Path(folder) / "settings.json"
            self.server.productivity_file = Path(folder) / "productivity.json"
            # Legacy v1 settings are preserved & migrated automatically
            self.server.settings_file.write_text(json.dumps({"city": "Mumbai", "photo": {"mode": "single", "interval": 45, "x": 20, "y": 80, "clock": "center", "shade": 10}}))
            st, raw, _ = self.request("/api/settings", headers={"X-PhoneBox-Key": "a" * 64})
            self.assertEqual(st, 200)
            migrated = json.loads(raw)
            self.assertEqual(migrated["schemaVersion"], 2)
            self.assertEqual(migrated["city"], "Mumbai")
            self.assertEqual(migrated["photo"]["interval"], 45)
            # Update theme then reset defaults: preserves city/photo
            self.request("/api/settings", "POST", json.dumps({"theme": "ocean"}), headers)
            st, raw, _ = self.request("/api/settings/reset", "POST", "{}", headers)
            self.assertEqual(st, 200)
            reset_data = json.loads(raw)
            self.assertEqual(reset_data["theme"], "")
            self.assertEqual(reset_data["city"], "Mumbai")
            # Manifest + Wallpaper Library + optimized asset caching
            self.assertEqual(self.request("/manifest.webmanifest")[0], 200)
            st, raw, _ = self.request("/api/wallpapers", headers={"X-PhoneBox-Key": "a" * 64})
            self.assertEqual(st, 200)
            items = json.loads(raw)["items"]
            self.assertGreaterEqual(len(items), 28)
            for item in items:
                st, img, _ = self.request(item["url"], headers={"X-PhoneBox-Key": "a" * 64})
                self.assertEqual((st, img[:3]), (200, b"\xff\xd8\xff"))
            self.assertEqual(self.request("/wallpapers/../secret.jpg", headers={"X-PhoneBox-Key": "a" * 64})[0], 404)
            # Productivity persistence
            st, raw, _ = self.request("/api/productivity", "POST", json.dumps({"todos": [{"id": "1", "text": "Test task", "done": False}], "reminders": []}), headers)
            self.assertEqual((st, json.loads(raw)["todos"][0]["text"]), (200, "Test task"))


class NativeArchitectureTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.released = threading.Event()
        self.fake_renderer = type("R", (), {
            "snapshot": lambda s: "frame",
            "close": lambda s: self.released.set(),
            "set_paused": lambda s, p: None,
        })()
        self.server = DashboardServer(
            ("127.0.0.1", 0), "a" * 64,
            renderer_factory=lambda: self.fake_renderer,
        )
        tdir = Path(self.tmp.name)
        self.server.photo_dir = tdir
        self.server.album_dir = tdir / "album"
        self.server.notes_file = tdir / "notes.json"
        self.server.settings_file = tdir / "settings.json"
        self.server.productivity_file = tdir / "productivity.json"
        self.server.focus_file = tdir / "focus.json"
        self.server.renderer = self.fake_renderer
        self.server.native_bridge = NativeBridge(self.server, bind="127.0.0.1", stream_port=0, local_addrs_fn=lambda: ["127.0.0.1"])
        self.port = self.server.server_port
        self.stream_port = self.server.native_bridge.stream_port
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(2)
        try:
            self.tmp.cleanup()
        except OSError:
            import shutil
            time.sleep(0.2)
            shutil.rmtree(self.tmp.name, ignore_errors=True)

    def test_udp_discovery_and_tcp_ndjson_delta_and_migration(self):
        # 1. UDP Discovery
        ds = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        ds.settimeout(2.5)
        ds.sendto(b"PHONEBOX_DISCOVER", ("127.0.0.1", self.stream_port))
        pkt, _ = ds.recvfrom(1024)
        ds.close()
        disc = json.loads(pkt.decode("utf-8"))
        self.assertEqual(disc["app"], "phonebox-lite")
        self.assertEqual(disc["streamPort"], self.stream_port)

        # 2. TCP persistent stream auth + hello + inline fetch + native renderer release
        sock = socket.create_connection(("127.0.0.1", self.stream_port), timeout=3.0)
        sock.sendall((json.dumps({"key": "a" * 64, "client": "android-native", "screen": "clock", "mode": "native"}) + "\n").encode("utf-8"))
        f = sock.makefile("r", encoding="utf-8")
        hello = json.loads(f.readline())
        self.assertEqual(hello["type"], "hello")
        self.assertTrue(self.released.wait(2.0))

        # Test inline fetch (used on USB ADB forward without adb reverse)
        sock.sendall((json.dumps({"type": "fetch", "id": 42, "path": "/api/wallpapers"}) + "\n").encode("utf-8"))
        deadline = time.monotonic() + 3.0
        got_fetch = None
        while time.monotonic() < deadline:
            msg = json.loads(f.readline())
            if msg.get("type") == "fetch_resp" and msg.get("id") == 42:
                got_fetch = msg
                break
        self.assertIsNotNone(got_fetch)
        self.assertTrue(got_fetch["ok"])
        self.assertGreaterEqual(len(got_fetch["json"]["items"]), 28)

        # Test inline artwork fetch strips data URI cleanly
        fake_art_bytes = b"\xff\xd8\xffFAKEJPEG"
        fake_data_url = "data:image/jpeg;base64," + base64.b64encode(fake_art_bytes).decode("ascii")
        self.server.media = type("M", (), {
            "snapshot": lambda s: {"available": True, "title": "Song", "artist": "Art", "status": "Playing", "position": 12.5, "duration": 120.0, "artwork": fake_data_url},
            "process": None,
            "close": lambda s: None,
        })()
        sock.sendall((json.dumps({"type": "fetch", "id": 44, "path": "/api/media/art?id=123"}) + "\n").encode("utf-8"))
        deadline = time.monotonic() + 3.0
        got_art = None
        while time.monotonic() < deadline:
            msg = json.loads(f.readline())
            if msg.get("type") == "fetch_resp" and msg.get("id") == 44:
                got_art = msg
                break
        self.assertIsNotNone(got_art)
        self.assertTrue(got_art["ok"])
        self.assertEqual(base64.b64decode(got_art["b64"]), fake_art_bytes)

        # Test note sync via TCP stream and wait for ack
        sock.sendall((json.dumps({"type": "notes", "id": 43, "text": "Saved via Native TCP"}) + "\n").encode("utf-8"))
        deadline = time.monotonic() + 3.0
        got_ack = False
        while time.monotonic() < deadline:
            msg = json.loads(f.readline())
            if msg.get("type") == "ack" and msg.get("id") == 43:
                got_ack = msg.get("ok")
                break
        self.assertTrue(got_ack)
        f.close()
        sock.close()
        self.assertEqual(self.server.read_notes(), "Saved via Native TCP")

        # 3. Migration export, diagnostics, and APK download
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=3)
        headers = {"X-PhoneBox-Key": "a" * 64}
        conn.request("GET", "/api/migrate/export", headers=headers)
        r_mig = conn.getresponse()
        mig = json.loads(r_mig.read().decode("utf-8"))
        self.assertEqual((r_mig.status, mig["version"], mig["note"]), (200, 2, "Saved via Native TCP"))

        conn.request("GET", "/api/diagnostics", headers=headers)
        r_diag = conn.getresponse()
        diag = json.loads(r_diag.read().decode("utf-8"))
        self.assertEqual(r_diag.status, 200)
        self.assertFalse(diag["desktopRendererActive"])

        conn.request("GET", "/download/PhoneBox.apk")
        r_apk = conn.getresponse()
        apk_bytes = r_apk.read()
        self.assertEqual(r_apk.status, 200)
        self.assertEqual(apk_bytes[:4], b"PK\x03\x04")
        conn.close()

    def test_usb_forward_reverse_connect_accept(self):
        # Emulates Android API 17 USB ServerSocket accepted by PC via connect_usb_once
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.bind(("127.0.0.1", 0))
        srv.listen(1)
        srv.settimeout(3.0)
        uport = srv.getsockname()[1]

        res_holder = {}
        threading.Thread(target=lambda: res_holder.update({"r": self.server.native_bridge.connect_usb_once("127.0.0.1", uport)}), daemon=True).start()
        tab_sock, _ = srv.accept()
        tab_sock.settimeout(3.0)
        tab_sock.sendall((json.dumps({"key": "a" * 64, "client": "android-native", "screen": "home", "mode": "native"}) + "\n").encode("utf-8"))
        tf = tab_sock.makefile("r", encoding="utf-8")
        hello = json.loads(tf.readline())
        self.assertEqual(hello["type"], "hello")
        tf.close()
        tab_sock.close()
        srv.close()


class NativeStatsTests(unittest.TestCase):
    @unittest.skipUnless(sys.platform == "win32", "Windows APIs")
    def test_real_windows_metrics_are_plausible(self):
        stats = WindowsStats()
        stats.read()
        time.sleep(0.15)
        state = stats.read()
        self.assertGreaterEqual(state["cpu"], 0)
        self.assertLessEqual(state["cpu"], 100)
        self.assertGreater(state["memory"]["total"], 0)
        self.assertLessEqual(state["memory"]["used"], state["memory"]["total"])
        self.assertGreater(state["disk"]["total"], state["disk"]["free"])
        for rate in state["network"].values():
            if rate is not None:
                self.assertGreaterEqual(rate, 0)

    @unittest.skipUnless(sys.platform == "win32", "Windows APIs")
    def test_music_agent_and_passive_peek(self):
        agent = Path(__file__).resolve().parents[1] / "music_agent.exe"
        ps_worker = Path(__file__).resolve().parents[1] / "music.ps1"
        self.assertTrue(agent.exists() or ps_worker.exists(), "music worker missing")
        try:
            proc = subprocess.Popen(
                [str(agent)],
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
            )
        except OSError:
            proc = subprocess.Popen(
                ["powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", str(ps_worker)],
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
            )
        try:
            proc.stdin.write(json.dumps({"action": "state"}) + "\n")
            proc.stdin.flush()
            line = proc.stdout.readline()
            data = json.loads(line)
            self.assertIn("available", data)
            self.assertIn("status", data)
            self.assertIn("source", data)
            self.assertIn("volume", data)
        finally:
            try:
                proc.terminate()
                proc.wait(timeout=3)
            finally:
                for s in (proc.stdin, proc.stdout, proc.stderr):
                    try:
                        if s: s.close()
                    except Exception:
                        pass

        m = Media()
        m.active_until = 0.0
        self.assertEqual(m.peek_passive()["status"], "Stopped")
        self.assertEqual(m.active_until, 0.0)


class HoroscopeAndYouTubeTests(unittest.TestCase):
    def setUp(self):
        self.server = DashboardServer(("127.0.0.1", 0), "a" * 64)
        self.port = self.server.server_port
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(2)

    def test_youtube_topic_cleaning_and_daily_horoscope_api(self):
        self.assertEqual(clean_track_query("Shubh - Still Rollin (Full Audio)", "Shubh - Topic"), ("Still Rollin", "Shubh"))
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=8)
        headers = {"Content-Type": "application/json", "X-PhoneBox-Key": "a" * 64}
        with tempfile.TemporaryDirectory() as folder:
            self.server.photo_dir = Path(folder)
            self.server.settings_file = Path(folder) / "settings.json"
            self.server.horoscope_file = Path(folder) / "horoscope_cache.json"

            conn.request("POST", "/api/view", '{"view":"horoscope"}', headers)
            r_view = conn.getresponse()
            r_view.read()
            self.assertEqual(r_view.status, 200)
            self.assertEqual(self.server.display_view, "horoscope")

            conn.request("POST", "/api/horoscope", '{"sign":"invalid_sign"}', headers)
            r_bad = conn.getresponse()
            r_bad.read()
            self.assertEqual(r_bad.status, 400)

            conn.request("POST", "/api/horoscope", '{"sign":"leo"}', headers)
            r_post = conn.getresponse()
            post_data = json.loads(r_post.read().decode("utf-8"))
            self.assertEqual(r_post.status, 200)
            self.assertTrue(post_data["available"])
            self.assertEqual(post_data["sign"], "leo")
            self.assertGreater(len(post_data["horoscope"]), 20)

            conn.request("GET", "/api/horoscope?sign=scorpio", headers=headers)
            r_get = conn.getresponse()
            get_data = json.loads(r_get.read().decode("utf-8"))
            self.assertEqual(r_get.status, 200)
            self.assertEqual(get_data["sign"], "scorpio")
            self.assertEqual(self.server.peek_horoscope()["sign"], "leo")

            bridge_fetch = self.server.native_bridge._exec_fetch("/api/horoscope?sign=virgo") if self.server.native_bridge else None
            if bridge_fetch is not None:
                self.assertTrue(bridge_fetch["ok"])
                self.assertEqual(bridge_fetch["json"]["sign"], "virgo")
        conn.close()

    def test_fallback_album_art_and_github_shortcut(self):
        self.assertEqual(SHORTCUT_URLS.get("github"), "https://github.com/dhruvaggarwal2810")
        self.assertGreaterEqual(len(SHORTCUT_URLS), 8)

        fake_png = b"\x89PNG\r\n\x1a\nFAKE_ALBUM_ART"
        fake_etag = "fb-1234567890"
        with self.server.art_lock:
            self.server.art_cache["Starboy|The Weeknd"] = (fake_png, "image/png", fake_etag)

        class StubMedia:
            def snapshot(self):
                return {"available": True, "title": "Starboy", "artist": "The Weeknd", "album": "", "status": "Playing", "artwork": ""}
            def peek_passive(self):
                return self.snapshot()
            def close(self):
                pass

        orig_media = self.server.media
        self.server.media = StubMedia()
        try:
            enriched = self.server.enrich_media(self.server.media.snapshot(), strip_b64=True)
            self.assertEqual(enriched["artId"], fake_etag)

            conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)
            headers = {"X-PhoneBox-Key": "a" * 64}
            conn.request("GET", "/api/lite", headers=headers)
            r_lite = conn.getresponse()
            lite_data = json.loads(r_lite.read().decode("utf-8"))
            self.assertEqual(r_lite.status, 200)
            self.assertEqual(lite_data["media"]["artId"], fake_etag)

            conn.request("GET", "/api/media/art?id=" + fake_etag, headers=headers)
            r_art = conn.getresponse()
            art_bytes = r_art.read()
            self.assertEqual(r_art.status, 200)
            self.assertEqual(dict(r_art.getheaders()).get("Content-Type"), "image/png")
            self.assertEqual(art_bytes, fake_png)

            bridge_art = self.server.native_bridge._exec_fetch("/api/media/art") if self.server.native_bridge else None
            if bridge_art is not None:
                self.assertTrue(bridge_art["ok"])
                self.assertEqual(base64.b64decode(bridge_art["b64"]), fake_png)
            conn.close()
        finally:
            self.server.media = orig_media

    def test_apk_head_get_range_and_version(self):
        apk_file = Path(__file__).resolve().parents[2] / "phonebox-android" / "dist" / "PhoneBox.apk"
        self.assertTrue(apk_file.is_file(), "PhoneBox.apk missing")
        size = apk_file.stat().st_size

        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)
        for path in ("/download/PhoneBox.apk", "/apk", "/download"):
            conn.request("HEAD", path)
            r_head = conn.getresponse()
            r_head.read()
            self.assertEqual(r_head.status, 200)
            self.assertEqual(dict(r_head.getheaders()).get("Content-Length"), str(size))
            self.assertEqual(dict(r_head.getheaders()).get("Content-Type"), "application/vnd.android.package-archive")

        conn.request("GET", "/download/PhoneBox.apk", headers={"Range": "bytes=0-63"})
        r_rng = conn.getresponse()
        part = r_rng.read()
        self.assertEqual(r_rng.status, 206)
        self.assertEqual(len(part), 64)
        self.assertTrue(part.startswith(b"PK"))

        conn.request("GET", "/api/app/version")
        r_ver = conn.getresponse()
        ver = json.loads(r_ver.read().decode("utf-8"))
        self.assertEqual(r_ver.status, 200)
        self.assertEqual(ver["versionCode"], 30)
        self.assertEqual(ver["version"], "2.7.2")
        self.assertEqual(ver["apkSize"], size)
        conn.close()

    def _bind_temp_dir(self, folder):
        p = Path(folder)
        self.server.photo_dir = p
        self.server.notes_file = p / "notes.json"
        self.server.productivity_file = p / "productivity.json"
        self.server.focus_file = p / "focus.json"
        self.server.settings_file = p / "settings.json"
        self.server.horoscope_file = p / "horoscope_cache.json"
        self.server.connection_file = p / "connection.json"
        self.server.album_dir = p / "album"
        self.server.album_dir.mkdir(parents=True, exist_ok=True)

    def test_outbox_idempotency_and_revision_conflict_http_and_tcp(self):
        with tempfile.TemporaryDirectory() as folder:
            self._bind_temp_dir(folder)
            key = "a" * 64
            headers = {"X-PhoneBox-Key": key, "Content-Type": "application/json"}
            conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)

            # 1. Snapshot exposes revisions map
            conn.request("GET", "/api/core/v1/snapshot", headers={"X-PhoneBox-Key": key})
            snap = json.loads(conn.getresponse().read().decode("utf-8"))
            base_rev = snap["revisions"]["notes"]

            # 2. First mutation with mutationId advances revision and is idempotent on replay
            mut_id = "mut-note-001"
            body1 = json.dumps({"text": "Tablet Draft 1", "mutationId": mut_id, "baseRevision": base_rev})
            conn.request("POST", "/api/notes", body=body1, headers=headers)
            r1 = conn.getresponse()
            j1 = json.loads(r1.read().decode("utf-8"))
            self.assertEqual(r1.status, 200)
            self.assertTrue(j1["ok"])
            rev_after = j1["revision"]
            self.assertEqual(rev_after, base_rev + 1)

            # Duplicate retry with same mutationId returns idempotent ok without advancing revision
            conn.request("POST", "/api/notes", body=body1, headers=headers)
            r_dup = conn.getresponse()
            j_dup = json.loads(r_dup.read().decode("utf-8"))
            self.assertEqual(r_dup.status, 200)
            self.assertTrue(j_dup.get("idempotent"))
            self.assertEqual(j_dup["revision"], rev_after)

            # 3. Stale baseRevision (different text) raises HTTP 409 Conflict without silently overwriting!
            body_conflict = json.dumps({"text": "Conflicting Stale Edit", "mutationId": "mut-note-stale", "baseRevision": base_rev})
            conn.request("POST", "/api/notes", body=body_conflict, headers=headers)
            r_conf = conn.getresponse()
            j_conf = json.loads(r_conf.read().decode("utf-8"))
            self.assertEqual(r_conf.status, 409)
            self.assertTrue(j_conf["conflict"])
            self.assertEqual(j_conf["revision"], rev_after)
            self.assertEqual(j_conf["serverDocument"]["text"], "Tablet Draft 1")
            self.assertEqual(self.server.read_notes(), "Tablet Draft 1")
            conn.close()

            # 4. Same conflict/idempotency over TCP NDJSON bridge
            bridge = NativeBridge(self.server, bind="127.0.0.1", stream_port=0, local_addrs_fn=lambda: ["127.0.0.1"])
            self.server.native_bridge = bridge
            s = socket.create_connection(("127.0.0.1", bridge.stream_port), timeout=4)
            try:
                s.sendall((json.dumps({"key": key, "client": "android-native", "screen": "notes", "mode": "balanced"}) + "\n").encode("utf-8"))
                buf = b""
                while b"\n" not in buf:
                    buf += s.recv(4096)
                hello_line, buf = buf.split(b"\n", 1)
                hello = json.loads(hello_line.decode("utf-8"))
                self.assertEqual(hello["revisions"]["notes"], rev_after)

                # Stale baseRevision over TCP sends ack with conflict=True
                s.sendall((json.dumps({
                    "type": "notes", "id": 77, "mutationId": "mut-tcp-stale",
                    "baseRevision": base_rev, "text": "Should Conflict Over TCP"
                }) + "\n").encode("utf-8"))
                ack_msg = None
                deadline = time.monotonic() + 3.0
                while time.monotonic() < deadline:
                    while b"\n" not in buf:
                        buf += s.recv(4096)
                    line, buf = buf.split(b"\n", 1)
                    msg = json.loads(line.decode("utf-8"))
                    if msg.get("type") == "ack" and msg.get("id") == 77:
                        ack_msg = msg
                        break
                self.assertIsNotNone(ack_msg)
                self.assertTrue(ack_msg["conflict"])
                self.assertEqual(self.server.read_notes(), "Tablet Draft 1")
            finally:
                s.close()
                bridge.close()
                self.server.native_bridge = None

    def test_chunked_binary_fetch_resume_and_cancel_tcp(self):
        import hashlib, os
        with tempfile.TemporaryDirectory() as folder:
            self._bind_temp_dir(folder)
            # Write a > 70 KiB album image so transfer spans multiple <= 64 KiB chunks
            raw_img = b"FAKEJPEG" + os.urandom(72 * 1024)
            expected_sha = hashlib.sha256(raw_img).hexdigest()
            album_file = self.server.album_dir / "chunk-test.jpg"
            album_file.write_bytes(raw_img)

            key = "a" * 64
            bridge = NativeBridge(self.server, bind="127.0.0.1", stream_port=0, local_addrs_fn=lambda: ["127.0.0.1"])
            self.server.native_bridge = bridge
            s = socket.create_connection(("127.0.0.1", bridge.stream_port), timeout=5)
            s.sendall((json.dumps({"key": key, "client": "android-native", "screen": "photos", "mode": "balanced"}) + "\n").encode("utf-8"))
            f = s.makefile("r", encoding="utf-8")
            try:
                json.loads(f.readline())  # hello

                # Request chunked fetch with 32 KiB chunks starting at offset=16384 (resume scenario)
                resume_off = 16384
                s.sendall((json.dumps({
                    "type": "fetch", "id": 91, "path": "/album/chunk-test.jpg",
                    "chunked": True, "chunkSize": 32768, "offset": resume_off
                }) + "\n").encode("utf-8"))

                begin_msg = None
                end_msg = None
                assembled = bytearray(raw_img[:resume_off])
                while True:
                    pkt = json.loads(f.readline())
                    t = pkt.get("type")
                    if t == "fetch_begin" and pkt.get("id") == 91:
                        begin_msg = pkt
                    elif t == "fetch_chunk" and pkt.get("id") == 91:
                        blk = base64.b64decode(pkt["b64"])
                        self.assertLessEqual(len(blk), 65536)
                        self.assertEqual(pkt["offset"], len(assembled))
                        assembled.extend(blk)
                    elif t == "fetch_end" and pkt.get("id") == 91:
                        end_msg = pkt
                        break

                self.assertIsNotNone(begin_msg)
                self.assertEqual(begin_msg["sha256"], expected_sha)
                self.assertTrue(end_msg["ok"])
                self.assertEqual(bytes(assembled), raw_img)
            finally:
                f.close()
                s.close()
                bridge.close()
                self.server.native_bridge = None

    def test_device_pairing_hmac_rotation_and_revocation(self):
        import hashlib, hmac as _hmac
        with tempfile.TemporaryDirectory() as folder:
            self._bind_temp_dir(folder)
            conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)

            # Pair a named tablet device
            conn.request("POST", "/api/pair", body=json.dumps({
                "code": self.server.pin, "deviceId": "hp7-test-tab", "deviceName": "HP 7 Plus"
            }), headers={"Content-Type": "application/json"})
            r_pair = conn.getresponse()
            pair_j = json.loads(r_pair.read().decode("utf-8"))
            self.assertEqual(r_pair.status, 200)
            dev_key = pair_j["key"]
            self.assertEqual(len(dev_key), 64)

            # Signed request succeeds; tampered body fails 401
            ts = str(int(time.time() * 1000))
            nonce = "testnonce12345"
            canon = "v1|GET|/api/core/v1/snapshot|%s|%s|%s" % (ts, nonce, hashlib.sha256(b"").hexdigest())
            sig = _hmac.new(dev_key.encode("utf-8"), canon.encode("utf-8"), hashlib.sha256).hexdigest()
            conn.request("GET", "/api/core/v1/snapshot", headers={
                "X-PhoneBox-Key": dev_key,
                "X-PhoneBox-Device": "hp7-test-tab",
                "X-PhoneBox-Ts": ts,
                "X-PhoneBox-Nonce": nonce,
                "X-PhoneBox-Sig": sig,
            })
            r_sig_ok = conn.getresponse()
            r_sig_ok.read()
            self.assertEqual(r_sig_ok.status, 200)

            # Wrong signature rejected (replay or bad sig)
            conn.request("GET", "/api/core/v1/snapshot", headers={
                "X-PhoneBox-Key": dev_key,
                "X-PhoneBox-Device": "hp7-test-tab",
                "X-PhoneBox-Ts": ts,
                "X-PhoneBox-Nonce": "freshnonce999",
                "X-PhoneBox-Sig": "0" * 64,
            })
            r_sig_bad = conn.getresponse()
            r_sig_bad.read()
            self.assertEqual(r_sig_bad.status, 401)

            # Loopback device list redacts key
            conn.request("GET", "/api/local/devices")
            devs = json.loads(conn.getresponse().read().decode("utf-8"))["devices"]
            found = [d for d in devs if d["deviceId"] == "hp7-test-tab"]
            self.assertEqual(len(found), 1)
            self.assertTrue(found[0]["keyHint"].endswith(dev_key[-4:]))
            self.assertNotIn("key", found[0])

            # Revoke device via loopback endpoint -> old device key fails 401
            conn.request("POST", "/api/local/devices/revoke", body=json.dumps({"deviceId": "hp7-test-tab"}), headers={"Content-Type": "application/json"})
            r_rev = conn.getresponse()
            r_rev.read()
            self.assertEqual(r_rev.status, 200)

            conn.request("GET", "/api/core/v1/snapshot", headers={"X-PhoneBox-Key": dev_key, "X-PhoneBox-Device": "hp7-test-tab"})
            r_after_rev = conn.getresponse()
            r_after_rev.read()
            self.assertEqual(r_after_rev.status, 401)
            conn.close()

    def test_aggregate_demand_across_clients(self):
        with tempfile.TemporaryDirectory() as folder:
            self._bind_temp_dir(folder)
            # Two HTTP clients: one on "home_quiet" (fast stats, no media), one on "clock" Eco -> fast stats, media_wanted False
            key = "a" * 64
            conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)
            conn.request("GET", "/api/lite?screen=home_quiet&perf=balanced", headers={"X-PhoneBox-Key": key, "X-PhoneBox-Device": "tab-1"})
            conn.getresponse().read()
            conn.request("GET", "/api/lite?screen=clock&perf=eco", headers={"X-PhoneBox-Key": key, "X-PhoneBox-Device": "tab-2"})
            conn.getresponse().read()

            d = self.server.effective_demand()
            self.assertTrue(d["active"])
            self.assertEqual(d["interval"], 1.5)
            self.assertFalse(d["media_wanted"])

            # Adding a client on "music" raises media_wanted without breaking fast telemetry
            conn.request("GET", "/api/lite?screen=music&perf=balanced", headers={"X-PhoneBox-Key": key, "X-PhoneBox-Device": "tab-3"})
            conn.getresponse().read()
            d2 = self.server.effective_demand()
            self.assertTrue(d2["media_wanted"])
            conn.close()

    @staticmethod
    def _recv_ndjson_until(sock, rx_buf, timeout_s):
        sock.settimeout(timeout_s)
        while True:
            nl = rx_buf.find(b"\n")
            if nl >= 0:
                line = bytes(rx_buf[:nl]).decode("utf-8", "replace")
                del rx_buf[:nl + 1]
                return json.loads(line)
            chunk = sock.recv(4096)
            if not chunk:
                raise EOFError("Socket closed by server")
            rx_buf.extend(chunk)

    @staticmethod
    def _signed_headers(key, dev_id, method, path_with_query, body_bytes=b"", ts_ms=None, nonce=None):
        import hashlib, hmac as _hmac, secrets as _sec
        ts = str(ts_ms if ts_ms is not None else int(time.time() * 1000))
        nc = nonce or ("n" + _sec.token_hex(8))
        bhash = hashlib.sha256(body_bytes or b"").hexdigest()
        canon = "v1|%s|%s|%s|%s|%s" % (method.upper(), path_with_query, ts, nc, bhash)
        sig = _hmac.new(key.encode("utf-8"), canon.encode("utf-8"), hashlib.sha256).hexdigest()
        return {
            "X-PhoneBox-Key": key,
            "X-PhoneBox-Device": dev_id,
            "X-PhoneBox-Ts": ts,
            "X-PhoneBox-Nonce": nc,
            "X-PhoneBox-Sig": sig,
        }

    def test_legacy_desktop_writes_advance_revisions_and_block_stale_tablet_all_docs(self):
        with tempfile.TemporaryDirectory() as folder:
            self._bind_temp_dir(folder)
            key = "a" * 64
            headers = {"X-PhoneBox-Key": key, "Content-Type": "application/json"}
            conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)

            # Establish rev 1 via revisioned tablet writes for notes, productivity, and focus
            conn.request("POST", "/api/notes", body=json.dumps({"text": "Tab note v1", "mutationId": "n1", "baseRevision": 0}), headers=headers)
            r = conn.getresponse(); r.read()
            self.assertEqual(r.status, 200)
            conn.request("POST", "/api/productivity", body=json.dumps({"todos": [{"id": "1", "text": "Tab task", "done": False}], "reminders": [], "mutationId": "p1", "baseRevision": 0}), headers=headers)
            r = conn.getresponse(); r.read()
            self.assertEqual(r.status, 200)
            conn.request("POST", "/api/focus", body=json.dumps({"duration": 1500, "left": 1400, "end": 0, "updated": 1000, "mutationId": "f1", "baseRevision": 0}), headers=headers)
            r = conn.getresponse(); r.read()
            self.assertEqual(r.status, 200)

            # Simulate legacy desktop / un-revisioned writes (must advance revision 1 -> 2!)
            conn.request("POST", "/api/notes", body=json.dumps({"text": "PC desktop note v2"}), headers=headers)
            r_n = json.loads(conn.getresponse().read().decode("utf-8"))
            self.assertEqual(r_n["revision"], 2)

            conn.request("POST", "/api/productivity", body=json.dumps({"todos": [{"id": "2", "text": "PC task v2", "done": True}], "reminders": []}), headers=headers)
            r_p = json.loads(conn.getresponse().read().decode("utf-8"))
            self.assertEqual(r_p["revision"], 2)

            conn.request("POST", "/api/focus", body=json.dumps({"duration": 3000, "left": 2900, "end": 0, "updated": 5000}), headers=headers)
            r_f = json.loads(conn.getresponse().read().decode("utf-8"))
            self.assertEqual(r_f["revision"], 2)

            # Stale tablet edits still carrying baseRevision=1 MUST get 409 Conflict across all 3 docs!
            conn.request("POST", "/api/notes", body=json.dumps({"text": "Stale note", "mutationId": "n2", "baseRevision": 1}), headers=headers)
            rn_conf = conn.getresponse()
            rn_j = json.loads(rn_conf.read().decode("utf-8"))
            self.assertEqual((rn_conf.status, rn_j["conflict"], rn_j["revision"]), (409, True, 2))
            self.assertEqual(self.server.read_notes(), "PC desktop note v2")

            conn.request("POST", "/api/productivity", body=json.dumps({"todos": [{"id": "3", "text": "Stale todo", "done": False}], "reminders": [], "mutationId": "p2", "baseRevision": 1}), headers=headers)
            rp_conf = conn.getresponse()
            rp_j = json.loads(rp_conf.read().decode("utf-8"))
            self.assertEqual((rp_conf.status, rp_j["conflict"], rp_j["revision"]), (409, True, 2))
            self.assertEqual(self.server.read_productivity()["todos"][0]["text"], "PC task v2")

            conn.request("POST", "/api/focus", body=json.dumps({"duration": 900, "left": 800, "end": 0, "updated": 9000, "mutationId": "f2", "baseRevision": 1}), headers=headers)
            rf_conf = conn.getresponse()
            rf_j = json.loads(rf_conf.read().decode("utf-8"))
            self.assertEqual((rf_conf.status, rf_j["conflict"], rf_j["revision"]), (409, True, 2))
            self.assertEqual(self.server.read_focus()["duration"], 3000)

            # Future baseRevision rejected with 409; negative/non-int rejected with 400
            conn.request("POST", "/api/notes", body=json.dumps({"text": "Future rev", "mutationId": "nf", "baseRevision": 99}), headers=headers)
            r_fut = conn.getresponse(); r_fut.read()
            self.assertEqual(r_fut.status, 409)
            conn.request("POST", "/api/notes", body=json.dumps({"text": "Bad rev", "mutationId": "nb", "baseRevision": -1}), headers=headers)
            r_bad = conn.getresponse(); r_bad.read()
            self.assertEqual(r_bad.status, 400)

            # Authoritative revisioned focus update with baseRevision==cur_rev succeeds even if client clock slightly lags PC updated
            conn.request("POST", "/api/focus", body=json.dumps({"duration": 600, "left": 500, "end": 0, "updated": 2000, "mutationId": "f3", "baseRevision": 2}), headers=headers)
            rf_ok = conn.getresponse()
            rf_ok_j = json.loads(rf_ok.read().decode("utf-8"))
            self.assertEqual(rf_ok.status, 200)
            self.assertEqual(rf_ok_j["focus"]["duration"], 600)
            self.assertGreater(rf_ok_j["focus"]["updated"], 5000)

            # Idempotency mismatch (same mutationId, different payload) rejected without corrupting state
            conn.request("POST", "/api/notes", body=json.dumps({"text": "Mutated payload!", "mutationId": "n1", "baseRevision": 2}), headers=headers)
            r_reuse = conn.getresponse()
            j_reuse = json.loads(r_reuse.read().decode("utf-8"))
            self.assertEqual((r_reuse.status, j_reuse["ok"]), (400, False))

            # Productivity delta propagates over live TCP NDJSON with revision
            bridge = NativeBridge(self.server, bind="127.0.0.1", stream_port=0, local_addrs_fn=lambda: ["127.0.0.1"])
            self.server.native_bridge = bridge
            s = socket.create_connection(("127.0.0.1", bridge.stream_port), timeout=4)
            try:
                s.sendall((json.dumps({"key": key, "client": "android-native", "screen": "notes", "mode": "balanced"}) + "\n").encode("utf-8"))
                rx = bytearray()
                hello = self._recv_ndjson_until(s, rx, 3.0)
                self.assertEqual(hello["revisions"]["productivity"], 2)
                conn.request("POST", "/api/productivity", body=json.dumps({"todos": [{"id": "4", "text": "Desktop delta task", "done": False}], "reminders": []}), headers=headers)
                rp_p = conn.getresponse(); rp_p.read()
                self.assertEqual(rp_p.status, 200)
                seen_prod = None
                deadline = time.monotonic() + 3.0
                while time.monotonic() < deadline:
                    pkt = self._recv_ndjson_until(s, rx, max(0.3, deadline - time.monotonic()))
                    if pkt.get("type") == "productivity":
                        seen_prod = pkt
                        break
                self.assertIsNotNone(seen_prod)
                self.assertEqual(seen_prod["revision"], 3)
                self.assertEqual(seen_prod["productivity"]["todos"][0]["text"], "Desktop delta task")
            finally:
                s.close()
                bridge.close()
                self.server.native_bridge = None

            # Crash journal recovery + persistence across simulated restart (cache cleared by rebinding sig)
            jp = Path(folder) / "doc_journal.json"
            revs_recover = {"notes": 5, "productivity": 3, "focus": 3}
            jp.write_text(json.dumps({
                "docPath": str(Path(folder) / "notes.json"),
                "docPayload": {"text": "Journal recovered note", "at": 123456},
                "revsPath": str(Path(folder) / "revisions.json"),
                "revisions": revs_recover,
            }), encoding="utf-8")
            self.server._doc_cache = None
            self.server._doc_cache_sig = None
            self.assertEqual(self.server.read_notes(), "Journal recovered note")
            self.assertEqual(self.server.get_revisions()["notes"], 5)
            self.assertFalse(jp.exists())

            # Concurrent writers under doc_lock produce consistent monotonic revisions
            errs = []
            def writer(idx):
                try:
                    self.server.apply_mutation("notes", {"text": "Concurrent note %d" % idx}, mutation_id="conc-%d" % idx, client_id="thr-%d" % idx)
                except Exception as exc:
                    errs.append(exc)
            threads = [threading.Thread(target=writer, args=(i,)) for i in range(6)]
            for t in threads: t.start()
            for t in threads: t.join(4)
            self.assertEqual(errs, [])
            self.assertEqual(self.server.get_revisions()["notes"], 11)
            conn.close()

    def test_device_binding_query_hmac_replay_usb_and_live_tcp_revocation(self):
        import hashlib, hmac as _hmac
        with tempfile.TemporaryDirectory() as folder:
            self._bind_temp_dir(folder)
            conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)

            # Pair Device A and Device B
            conn.request("POST", "/api/pair", body=json.dumps({"code": self.server.pin, "deviceId": "dev-a", "deviceName": "Tablet A"}), headers={"Content-Type": "application/json"})
            key_a = json.loads(conn.getresponse().read().decode("utf-8"))["key"]
            conn.request("POST", "/api/pair", body=json.dumps({"code": self.server.pin, "deviceId": "dev-b", "deviceName": "Tablet B"}), headers={"Content-Type": "application/json"})
            key_b = json.loads(conn.getresponse().read().decode("utf-8"))["key"]

            # 1. Wrong deviceId with valid Device A key MUST fail (both HTTP and USB loopback!)
            bad_h = self._signed_headers(key_a, "dev-b", "GET", "/api/core/v1/snapshot")
            conn.request("GET", "/api/core/v1/snapshot", headers=bad_h)
            r = conn.getresponse(); r.read()
            self.assertEqual(r.status, 401)
            bad_h2 = self._signed_headers(key_a, "", "GET", "/api/notes")
            conn.request("GET", "/api/notes", headers=bad_h2)
            r = conn.getresponse(); r.read()
            self.assertEqual(r.status, 401)

            # 2. Signed query-string request works; missing sig for enrolled device fails; replay fails; stale ts fails
            qpath = "/api/lite?screen=clock&perf=eco"
            ok_hdrs = self._signed_headers(key_a, "dev-a", "GET", qpath)
            conn.request("GET", qpath, headers=ok_hdrs)
            r = conn.getresponse(); r.read()
            self.assertEqual(r.status, 200)
            # Replay same nonce -> 401
            conn.request("GET", qpath, headers=ok_hdrs)
            r = conn.getresponse(); r.read()
            self.assertEqual(r.status, 401)
            # Unsigned HTTP from enrolled device -> 401
            conn.request("GET", "/api/notes", headers={"X-PhoneBox-Key": key_a, "X-PhoneBox-Device": "dev-a"})
            r = conn.getresponse(); r.read()
            self.assertEqual(r.status, 401)
            # Stale timestamp (> 5m) -> 401
            stale_hdrs = self._signed_headers(key_a, "dev-a", "GET", "/api/notes", ts_ms=int((time.time() - 600) * 1000))
            conn.request("GET", "/api/notes", headers=stale_hdrs)
            r = conn.getresponse(); r.read()
            self.assertEqual(r.status, 401)

            # 3. Live authenticated TCP connection for dev-a immediately disconnects when dev-a is revoked!
            bridge = NativeBridge(self.server, bind="127.0.0.1", stream_port=0, local_addrs_fn=lambda: ["127.0.0.1"])
            self.server.native_bridge = bridge
            ts_tcp = str(int(time.time() * 1000))
            nonce_tcp = "tcpnonce123456"
            canon_tcp = "tcp-v1|%s|%s|%s" % ("dev-a", ts_tcp, nonce_tcp)
            proof_tcp = _hmac.new(key_a.encode("utf-8"), canon_tcp.encode("utf-8"), hashlib.sha256).hexdigest()

            s = socket.create_connection(("127.0.0.1", bridge.stream_port), timeout=4)
            try:
                s.sendall((json.dumps({
                    "key": key_a, "deviceId": "dev-a", "ts": ts_tcp, "nonce": nonce_tcp, "proof": proof_tcp,
                    "client": "android-native", "screen": "notes", "mode": "balanced"
                }) + "\n").encode("utf-8"))
                rx = bytearray()
                hello = self._recv_ndjson_until(s, rx, 3.0)
                self.assertEqual(hello["type"], "hello")

                # Revoke dev-a -> existing TCP connection must terminate & reject commands!
                conn.request("POST", "/api/local/devices/revoke", body=json.dumps({"deviceId": "dev-a"}), headers={"Content-Type": "application/json"})
                r = conn.getresponse(); r.read()
                self.assertEqual(r.status, 200)

                closed_or_err = False
                deadline = time.monotonic() + 2.5
                while time.monotonic() < deadline:
                    try:
                        msg = self._recv_ndjson_until(s, rx, max(0.2, deadline - time.monotonic()))
                        if msg.get("type") == "auth_error":
                            closed_or_err = True
                            break
                    except EOFError:
                        closed_or_err = True
                        break
                self.assertTrue(closed_or_err, "live revoked TCP session must be closed immediately")
                # Even writing a note on the torn-down socket must fail / never persist
                try:
                    s.sendall((json.dumps({"type": "notes", "id": 11, "text": "Sneak after revoke"}) + "\n").encode("utf-8"))
                except OSError:
                    pass
                time.sleep(0.15)
                self.assertEqual(self.server.read_notes(), "")
            finally:
                s.close()

            # 4. Revoked dev-a cannot even use USB loopback HTTP fallback (/api/lite or /api/notes on 127.0.0.1)!
            rev_usb_hdrs = self._signed_headers(key_a, "dev-a", "GET", "/api/wallpapers")
            conn.request("GET", "/api/wallpapers", headers=rev_usb_hdrs)
            r = conn.getresponse(); r.read()
            self.assertEqual(r.status, 401)
            conn.request("POST", "/api/notes", body=b'{"text":"usb sneak"}', headers=dict(self._signed_headers(key_a, "dev-a", "POST", "/api/notes", b'{"text":"usb sneak"}'), **{"Content-Type": "application/json"}))
            r = conn.getresponse(); r.read()
            self.assertEqual(r.status, 401)

            # 5. Rotate Device B key -> live TCP session drops and old key_b becomes invalid
            ts_b = str(int(time.time() * 1000))
            nc_b = "tcpnonceb987654"
            proof_b = _hmac.new(key_b.encode("utf-8"), ("tcp-v1|dev-b|%s|%s" % (ts_b, nc_b)).encode("utf-8"), hashlib.sha256).hexdigest()
            sb = socket.create_connection(("127.0.0.1", bridge.stream_port), timeout=4)
            try:
                sb.sendall((json.dumps({"key": key_b, "deviceId": "dev-b", "ts": ts_b, "nonce": nc_b, "proof": proof_b, "client": "android-native", "screen": "clock", "mode": "eco"}) + "\n").encode("utf-8"))
                rxb = bytearray()
                self.assertEqual(self._recv_ndjson_until(sb, rxb, 3.0)["type"], "hello")
                conn.request("POST", "/api/local/keys/rotate", body=json.dumps({"deviceId": "dev-b"}), headers={"Content-Type": "application/json"})
                r = conn.getresponse(); r.read()
                self.assertEqual(r.status, 200)
                dropped = False
                deadline = time.monotonic() + 2.5
                while time.monotonic() < deadline:
                    try:
                        pkt = self._recv_ndjson_until(sb, rxb, max(0.2, deadline - time.monotonic()))
                        if pkt.get("type") == "auth_error":
                            dropped = True
                            break
                    except EOFError:
                        dropped = True
                        break
                self.assertTrue(dropped, "key rotation must disconnect active TCP socket")
            finally:
                sb.close()
                bridge.close()
                self.server.native_bridge = None

            conn.request("GET", "/api/core/v1/snapshot", headers=self._signed_headers(key_b, "dev-b", "GET", "/api/core/v1/snapshot"))
            r = conn.getresponse(); r.read()
            self.assertEqual(r.status, 401)
            conn.close()

    def test_idle_tcp_survives_past_12s_without_reconnect_and_dormant_media(self):
        with tempfile.TemporaryDirectory() as folder:
            self._bind_temp_dir(folder)
            snapshot_calls = []
            passive_calls = []
            class FakeMedia:
                def snapshot(self):
                    snapshot_calls.append(time.monotonic())
                    return {"available": False, "status": "Stopped"}
                def peek_passive(self):
                    passive_calls.append(time.monotonic())
                    return {"available": False, "status": "Stopped"}
            orig_media = self.server.media
            self.server.media = FakeMedia()
            disk_reads = []
            orig_read_notes_disk = self.server._read_notes_disk_unlocked
            def wrapped_read_notes():
                disk_reads.append(time.monotonic())
                return orig_read_notes_disk()
            self.server._read_notes_disk_unlocked = wrapped_read_notes
            try:
                bridge = NativeBridge(self.server, bind="127.0.0.1", stream_port=0, local_addrs_fn=lambda: ["127.0.0.1"])
                self.server.native_bridge = bridge
                s = socket.create_connection(("127.0.0.1", bridge.stream_port), timeout=20.0)
                rx = bytearray()
                s.sendall((json.dumps({"key": "a" * 64, "client": "android-native", "screen": "clock", "mode": "eco"}) + "\n").encode("utf-8"))
                hello = self._recv_ndjson_until(s, rx, 3.0)
                self.assertEqual(hello["type"], "hello")
                reads_after_hello = len(disk_reads)

                # Wait >14s completely idle with ZERO client TX on Clock Eco (must NOT drop at old 12s timeout!)
                saw_hb = False
                end_t = time.monotonic() + 14.5
                while time.monotonic() < end_t:
                    rem = max(0.3, end_t - time.monotonic())
                    try:
                        msg = self._recv_ndjson_until(s, rx, rem)
                    except socket.timeout:
                        break
                    if msg.get("type") == "hb":
                        saw_hb = True
                self.assertTrue(saw_hb, "expected server hb packet during >14s zero-TX idle window")
                self.assertEqual(len(disk_reads), reads_after_hello, "idle Clock connection must not re-read notes from disk")
                self.assertEqual(snapshot_calls, [], "Clock Eco must keep media helper completely dormant")
                self.assertGreater(len(passive_calls), 0)

                # Verify connection is still alive past 14.5s (with zero TX) by sending hb_ack and ping -> pong
                s.sendall((json.dumps({"type": "hb_ack", "ts": int(time.time() * 1000)}) + "\n").encode("utf-8"))
                s.sendall((json.dumps({"type": "ping", "id": 501}) + "\n").encode("utf-8"))
                pong = None
                dl = time.monotonic() + 3.0
                while time.monotonic() < dl:
                    m = self._recv_ndjson_until(s, rx, max(0.3, dl - time.monotonic()))
                    if m.get("type") == "pong" and m.get("id") == 501:
                        pong = m
                        break
                self.assertIsNotNone(pong, "idle Clock connection must still answer ping after 14.5s")

                # Disconnect cleans up client registration & TCP lease promptly
                s.close()
                dl_clean = time.monotonic() + 2.5
                while time.monotonic() < dl_clean and bridge.active_count() > 0:
                    time.sleep(0.05)
                self.assertEqual(bridge.active_count(), 0)
                d_idle = self.server.effective_demand()
                self.assertFalse(d_idle["media_wanted"])
                self.assertEqual(snapshot_calls, [])
            finally:
                try:
                    s.close()
                except Exception:
                    pass
                self.server._read_notes_disk_unlocked = orig_read_notes_disk
                self.server.media = orig_media
                bridge.close()
                self.server.native_bridge = None

    def test_multi_client_media_dormancy_on_screen_transition_and_disconnect(self):
        with tempfile.TemporaryDirectory() as folder:
            self._bind_temp_dir(folder)
            suspend_calls = []

            class SpyMedia:
                def snapshot(self):
                    return {"available": False, "status": "Stopped"}

                def peek_passive(self):
                    return {"available": False, "status": "Stopped"}

                def suspend_if_idle(self):
                    suspend_calls.append(time.monotonic())

            orig_media = self.server.media
            self.server.media = SpyMedia()
            bridge = NativeBridge(self.server, bind="127.0.0.1", stream_port=0, local_addrs_fn=lambda: ["127.0.0.1"])
            self.server.native_bridge = bridge
            s1 = socket.create_connection(("127.0.0.1", bridge.stream_port), timeout=5.0)
            s2 = socket.create_connection(("127.0.0.1", bridge.stream_port), timeout=5.0)
            rx1, rx2 = bytearray(), bytearray()
            try:
                s1.sendall((json.dumps({"key": "a" * 64, "client": "android-native", "screen": "music", "mode": "balanced"}) + "\n").encode("utf-8"))
                s2.sendall((json.dumps({"key": "a" * 64, "client": "android-native", "screen": "clock", "mode": "eco"}) + "\n").encode("utf-8"))
                self._recv_ndjson_until(s1, rx1, 3.0)
                self._recv_ndjson_until(s2, rx2, 3.0)
                self.assertTrue(self.server.reconcile_media_demand()["media_wanted"])

                # Client 2 goes idle while Client 1 stays on Music -> media must NOT suspend
                s2.sendall((json.dumps({"type": "status", "screen": "idle", "mode": "eco"}) + "\n").encode("utf-8"))
                time.sleep(0.25)
                self.assertEqual(suspend_calls, [], "active music client must prevent premature media suspend")

                # Once Client 1 leaves Music -> all clients non-media -> suspend_if_idle fires once
                s1.sendall((json.dumps({"type": "status", "screen": "idle", "mode": "eco"}) + "\n").encode("utf-8"))
                dl = time.monotonic() + 2.5
                while time.monotonic() < dl and not suspend_calls:
                    time.sleep(0.05)
                self.assertEqual(len(suspend_calls), 1, "leaving last media screen must suspend helper promptly")
                self.assertFalse(self.server.effective_demand()["media_wanted"])
            finally:
                for sc in (s1, s2):
                    try:
                        sc.close()
                    except Exception:
                        pass
                self.server.media = orig_media
                bridge.close()
                self.server.native_bridge = None

            # Verify Media.suspend_if_idle resets active_until and kills child process promptly
            real_media = Media()
            try:
                class DummyProc:
                    def __init__(self):
                        self.terminated = False
                        self.stdin = self
                        self.stdout = self
                    def poll(self): return None
                    def terminate(self): self.terminated = True
                    def kill(self): self.terminated = True
                    def wait(self, timeout=None): return 0
                    def close(self): pass
                dummy = DummyProc()
                real_media.process = dummy
                real_media.touch(60.0)
                real_media.suspend_if_idle()
                dl = time.monotonic() + 2.0
                while time.monotonic() < dl and real_media.process is not None:
                    time.sleep(0.02)
                self.assertIsNone(real_media.process)
                self.assertTrue(dummy.terminated)
            finally:
                real_media.close()

    def test_personal_photo_dual_routes_and_tcp_push(self):
        with tempfile.TemporaryDirectory() as folder:
            self._bind_temp_dir(folder)
            bridge = NativeBridge(self.server, bind="127.0.0.1", stream_port=0, local_addrs_fn=lambda: ["127.0.0.1"])
            self.server.native_bridge = bridge
            conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)
            s = socket.create_connection(("127.0.0.1", bridge.stream_port), timeout=5.0)
            rx = bytearray()
            try:
                key_headers = {"X-PhoneBox-Key": "a" * 64}
                s.sendall((json.dumps({"key": "a" * 64, "client": "android-native", "screen": "photos", "mode": "balanced"}) + "\n").encode("utf-8"))
                hello = self._recv_ndjson_until(s, rx, 3.0)
                self.assertEqual(hello["type"], "hello")
                self.assertIn("photo", hello)

                seq0 = self.server.change_seq
                bg_bytes = b"\xff\xd8\xff" + b"PHONEBOX_BG_TEST_PAYLOAD"
                fg_bytes = b"\x89PNG\r\n\x1a\n" + b"PHONEBOX_FG_TEST_PAYLOAD"

                conn.request("POST", "/api/local/photo/background", body=bg_bytes, headers={"Content-Length": str(len(bg_bytes))})
                r_bg = conn.getresponse()
                r_bg.read()
                self.assertEqual(r_bg.status, 200)
                self.assertGreater(self.server.change_seq, seq0)

                seq1 = self.server.change_seq
                conn.request("POST", "/api/local/photo/foreground", body=fg_bytes, headers={"Content-Length": str(len(fg_bytes))})
                r_fg = conn.getresponse()
                r_fg.read()
                self.assertEqual(r_fg.status, 200)
                self.assertGreater(self.server.change_seq, seq1)

                # Both /photo/* (Android) and /wallpaper/* (browser) HTTP routes must return exact bytes
                for path, expected in (
                    ("/photo/background", bg_bytes),
                    ("/wallpaper/background", bg_bytes),
                    ("/photo/foreground", fg_bytes),
                    ("/wallpaper/foreground", fg_bytes),
                ):
                    conn.request("GET", path, headers=key_headers)
                    resp = conn.getresponse()
                    got = resp.read()
                    self.assertEqual(resp.status, 200, path)
                    self.assertEqual(got, expected, path)

                # TCP binary fetch must serve both /photo/* and /wallpaper/*
                for path, expected in (("/photo/background", bg_bytes), ("/wallpaper/foreground", fg_bytes)):
                    res = bridge._exec_fetch(path)
                    self.assertTrue(res["ok"], path)
                    self.assertEqual(base64.b64decode(res["b64"]), expected, path)

                # TCP stream should push a "photo" update frame after photo mutation
                saw_photo_push = False
                dl = time.monotonic() + 2.5
                while time.monotonic() < dl:
                    msg = self._recv_ndjson_until(s, rx, max(0.2, dl - time.monotonic()))
                    if msg.get("type") == "photo":
                        ph = msg.get("photo") or {}
                        self.assertGreater(int(ph.get("background") or 0), 0)
                        self.assertGreater(int(ph.get("foreground") or 0), 0)
                        saw_photo_push = True
                        break
                self.assertTrue(saw_photo_push, "expected TCP push event of type 'photo' after upload")

                # Clearing background bumps change_seq and returns 404 on /photo/background
                seq2 = self.server.change_seq
                conn.request("POST", "/api/local/photo/clear-background", body=b"", headers={"Content-Length": "0"})
                r_clr = conn.getresponse()
                r_clr.read()
                self.assertEqual(r_clr.status, 200)
                self.assertGreater(self.server.change_seq, seq2)

                conn.request("GET", "/photo/background", headers=key_headers)
                r_gone = conn.getresponse()
                r_gone.read()
                self.assertEqual(r_gone.status, 404)
            finally:
                try:
                    s.close()
                except Exception:
                    pass
                conn.close()
                bridge.close()
                self.server.native_bridge = None

    def test_cookie_revocation_shortcuts_guard_and_keepalive_clear(self):
        with tempfile.TemporaryDirectory() as folder:
            self._bind_temp_dir(folder)
            self.server.save_settings({"city": "Mumbai", "customShortcuts": {"ok": "https://example.com"}})
            conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)
            try:
                # 1. Per-device pairing issues device-scoped pbl-screen cookie (never master token!)
                conn.request("POST", "/api/pair", body=json.dumps({
                    "code": self.server.pin, "deviceId": "cookie-tab-1", "deviceName": "Cookie Tablet"
                }), headers={"Content-Type": "application/json"})
                r_pair = conn.getresponse()
                raw_pair = r_pair.read().decode("utf-8")
                set_cookie = r_pair.getheader("Set-Cookie", "")
                self.assertEqual(r_pair.status, 200)
                dev_key = json.loads(raw_pair)["key"]
                cookie_kv = set_cookie.split(";", 1)[0]
                self.assertNotIn(self.server.token, cookie_kv)
                self.assertIn("cookie-tab-1:" + dev_key, cookie_kv)

                # Before revocation, device cookie passes screen_cookie() (503 since renderer is off, not 401)
                conn.request("GET", "/screen/frame.jpg", headers={"Cookie": cookie_kv})
                r_sc1 = conn.getresponse(); r_sc1.read()
                self.assertEqual(r_sc1.status, 503)

                # Revoking device immediately invalidates its pbl-screen cookie
                conn.request("POST", "/api/local/devices/revoke", body=json.dumps({"deviceId": "cookie-tab-1"}), headers={"Content-Type": "application/json"})
                r_rev = conn.getresponse(); r_rev.read()
                self.assertEqual(r_rev.status, 200)
                conn.request("GET", "/screen/frame.jpg", headers={"Cookie": cookie_kv})
                r_sc2 = conn.getresponse(); r_sc2.read()
                self.assertEqual(r_sc2.status, 401)

                # 2. Loopback client with X-PhoneBox-Key (e.g. USB ADB tablet) cannot overwrite city or customShortcuts via /api/settings
                conn.request("POST", "/api/pair", body=json.dumps({
                    "code": self.server.pin, "deviceId": "usb-tab-2", "deviceName": "USB Tablet"
                }), headers={"Content-Type": "application/json"})
                r_p2 = conn.getresponse()
                dev_key2 = json.loads(r_p2.read().decode("utf-8"))["key"]
                patch_body = json.dumps({"city": "InjectedCity", "customShortcuts": {"evil": "https://evil.invalid"}, "theme": "sage"})
                import hashlib, hmac as _hmac
                ts_s = str(int(time.time() * 1000))
                nonce_s = "usbsetnonce123"
                bhash = hashlib.sha256(patch_body.encode("utf-8")).hexdigest()
                canon_s = "v1|POST|/api/settings|%s|%s|%s" % (ts_s, nonce_s, bhash)
                sig_s = _hmac.new(dev_key2.encode("utf-8"), canon_s.encode("utf-8"), hashlib.sha256).hexdigest()
                h_set = {
                    "X-PhoneBox-Key": dev_key2,
                    "X-PhoneBox-Device": "usb-tab-2",
                    "X-PhoneBox-Ts": ts_s,
                    "X-PhoneBox-Nonce": nonce_s,
                    "X-PhoneBox-Sig": sig_s,
                    "Content-Type": "application/json",
                }
                conn.request("POST", "/api/settings", body=patch_body, headers=h_set)
                r_set = conn.getresponse()
                saved = json.loads(r_set.read().decode("utf-8"))
                self.assertEqual(r_set.status, 200)
                self.assertEqual(saved["city"], "Mumbai")
                self.assertEqual(saved["customShortcuts"], {"ok": "https://example.com"})
                self.assertEqual(saved["theme"], "sage")

                # 3. Invalid /api/local/shortcuts returns 400 cleanly
                conn.request("POST", "/api/local/shortcuts", body=json.dumps({"customShortcuts": {"bad": "javascript:alert(1)"}}), headers={"Content-Type": "application/json"})
                r_bad_sc = conn.getresponse(); r_bad_sc.read()
                self.assertEqual(r_bad_sc.status, 400)

                # 4. Keep-alive HTTP/1.1 connection stays clean after POST /api/local/album/clear with body='{}'
                conn.request("POST", "/api/local/album/clear", body=b"{}", headers={"Content-Type": "application/json", "Content-Length": "2"})
                r_ac = conn.getresponse(); r_ac.read()
                self.assertEqual(r_ac.status, 200)
                conn.request("GET", "/api/app/version")
                r_ver = conn.getresponse(); ver_j = json.loads(r_ver.read().decode("utf-8"))
                self.assertEqual(r_ver.status, 200)
                self.assertEqual(ver_j["versionCode"], 30)
            finally:
                conn.close()

    def test_apple_music_endpoints_guards_and_favorites_persistence(self):
        with tempfile.TemporaryDirectory() as folder:
            self._bind_temp_dir(folder)
            conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=4)
            try:
                key_headers = {"X-PhoneBox-Key": self.server.token, "Content-Type": "application/json"}
                bad_auth_headers = {"X-PhoneBox-Key": "wrong-key", "Content-Type": "application/json"}

                # 1. Auth & SSRF / parameter guards
                conn.request("GET", "/api/apple/art?u=https://is1-ssl.mzstatic.com/image/thumb/a.jpg", headers=bad_auth_headers)
                r_noauth = conn.getresponse(); r_noauth.read()
                self.assertEqual(r_noauth.status, 401)

                conn.request("GET", "/api/apple/art?u=https://evil.com/ssrf.jpg", headers={"X-PhoneBox-Key": self.server.token})
                r_evil_art = conn.getresponse(); r_evil_art.read()
                self.assertEqual(r_evil_art.status, 404)

                conn.request("GET", "/api/apple/album?id=notdigits", headers={"X-PhoneBox-Key": self.server.token})
                r_bad_alb = conn.getresponse(); r_bad_alb.read()
                self.assertEqual(r_bad_alb.status, 400)

                # 2. Control endpoint Apple Music deep-link allow-list + action dispatch
                for bad_ctl in (
                    {"kind": "apple_music", "action": "open", "url": "https://evil.com/album/1"},
                    {"kind": "apple_music", "action": "open", "url": "javascript:alert(1)"},
                    {"kind": "apple_music", "action": "exec", "url": "https://music.apple.com/us/album/1"},
                ):
                    conn.request("POST", "/api/control", body=json.dumps(bad_ctl), headers=key_headers)
                    r_bad_ctl = conn.getresponse(); r_bad_ctl.read()
                    self.assertEqual(r_bad_ctl.status, 400)

                with unittest.mock.patch("media.open_apple_music") as m_open:
                    target_url = "https://music.apple.com/us/album/voicenotes/1368889401"
                    conn.request("POST", "/api/control", body=json.dumps({
                        "kind": "apple_music", "action": "open", "url": target_url
                    }), headers=key_headers)
                    r_ok_ctl = conn.getresponse()
                    ok_ctl_j = json.loads(r_ok_ctl.read().decode("utf-8"))
                    self.assertEqual(r_ok_ctl.status, 200)
                    self.assertTrue(ok_ctl_j.get("ok"))
                    m_open.assert_called_once_with(target_url)

                # 3. Screen "artists" enables media demand for CoverFlow mini-player
                conn.request("POST", "/api/view", body=json.dumps({"view": "artists"}), headers=key_headers)
                r_view = conn.getresponse()
                view_j = json.loads(r_view.read().decode("utf-8"))
                self.assertEqual(r_view.status, 200)
                self.assertTrue(view_j.get("ok"))
                self.assertEqual(self.server.display_view, "artists")

                conn.request("GET", "/api/lite?screen=clock", headers={"X-PhoneBox-Key": self.server.token})
                r_st_clk = conn.getresponse(); r_st_clk.read()
                self.assertEqual(r_st_clk.status, 200)
                self.assertFalse(self.server.effective_demand()["media_wanted"])

                conn.request("GET", "/api/lite?screen=artists", headers={"X-PhoneBox-Key": self.server.token})
                r_st_art = conn.getresponse(); r_st_art.read()
                self.assertEqual(r_st_art.status, 200)
                self.assertTrue(self.server.effective_demand()["media_wanted"])

                # 4. Favorites add/remove, appearance reset preservation, and 24-artist cap
                conn.request("POST", "/api/apple/favorites", body=json.dumps({"action": "add", "name": "Daft Punk"}),
                             headers=bad_auth_headers)
                r_fav_unauth = conn.getresponse(); r_fav_unauth.read()
                self.assertEqual(r_fav_unauth.status, 401)

                conn.request("POST", "/api/apple/favorites", body=json.dumps({"action": "add", "name": "Daft Punk"}),
                             headers=key_headers)
                r_add = conn.getresponse()
                add_j = json.loads(r_add.read().decode("utf-8"))
                self.assertEqual(r_add.status, 200)
                self.assertEqual(add_j["favoriteArtists"][0], "Daft Punk")

                conn.request("POST", "/api/settings", body=json.dumps({"theme": "sage"}), headers=key_headers)
                r_th = conn.getresponse(); r_th.read()
                self.assertEqual(r_th.status, 200)

                conn.request("POST", "/api/settings/reset", body=b"{}", headers=key_headers)
                r_rst = conn.getresponse()
                rst_j = json.loads(r_rst.read().decode("utf-8"))
                self.assertEqual(r_rst.status, 200)
                self.assertIn("Daft Punk", rst_j.get("favoriteArtists", []))
                self.assertNotEqual(rst_j.get("theme"), "sage")

                conn.request("POST", "/api/apple/favorites", body=json.dumps({"action": "remove", "name": "daft punk"}),
                             headers=key_headers)
                r_rem = conn.getresponse()
                rem_j = json.loads(r_rem.read().decode("utf-8"))
                self.assertEqual(r_rem.status, 200)
                self.assertNotIn("Daft Punk", rem_j["favoriteArtists"])

                for idx in range(30):
                    conn.request("POST", "/api/apple/favorites", body=json.dumps({
                        "action": "add", "name": "Artist_%d" % idx
                    }), headers=key_headers)
                    r_cap = conn.getresponse()
                    cap_j = json.loads(r_cap.read().decode("utf-8"))
                    if r_cap.status == 400:
                        self.assertIn("24", cap_j.get("error", ""))
                        break
                else:
                    self.fail("Expected 24-artist limit 400 error")

                # 5. Curated default artists & pinned album IDs present
                from server import DEFAULT_FAVORITE_ARTISTS, FAVORITE_ARTIST_PINS
                for expected_art in (
                    "The Weeknd", "Cheema Y & Gur Sidhu", "Drake", "Don Toliver",
                    "Lithe", "Travis Scott", "The Neighbourhood",
                ):
                    self.assertIn(expected_art, DEFAULT_FAVORITE_ARTISTS)
                    self.assertIn(expected_art.lower(), FAVORITE_ARTIST_PINS)
                    self.assertGreater(len(FAVORITE_ARTIST_PINS[expected_art.lower()]), 0)

                # 6. media.open_apple_music validates host/scheme and rewrites https -> musics://
                from media import open_apple_music
                with self.assertRaises(ValueError):
                    open_apple_music("https://evil.com/album/1")
                with unittest.mock.patch("os.startfile", create=True) as m_start:
                    open_apple_music("https://music.apple.com/us/album/starboy/1440871397")
                    m_start.assert_called_once_with("musics://music.apple.com/us/album/starboy/1440871397")
            finally:
                conn.close()


if __name__ == "__main__":
    unittest.main()
