import http.client
import json
from pathlib import Path
import socket
import subprocess
import sys
import threading
import time
import unittest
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
        self.assertEqual(ver["versionCode"], 29)
        self.assertEqual(ver["version"], "2.7.1")
        self.assertEqual(ver["apkSize"], size)
        conn.close()


if __name__ == "__main__":
    unittest.main()
