from pathlib import Path
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from server import DashboardServer
from renderer import DesktopRenderer


class FixtureStats:
    def read(self):
        return {
            "host": "Test PC", "at": __import__("time").time_ns() // 1_000_000, "cpu": 18.0,
            "memory": {"percent": 48, "used": 8 * 1024 ** 3, "total": 16 * 1024 ** 3},
            "disk": {"name": "C:", "percent": 50, "free": 218 * 1024 ** 3, "total": 436 * 1024 ** 3},
            "network": {"down": 1_800_000, "up": 239_000}, "battery": None, "uptimeSec": 3600,
        }

server = DashboardServer(("127.0.0.1", 8782), "a" * 64, FixtureStats())
server.pin = "123456"
profile = tempfile.TemporaryDirectory(prefix="phonebox-ui-")
server.renderer = DesktopRenderer(server.server_port, "a" * 64, profile.name)
try:
    server.serve_forever()
finally:
    server.server_close()
    profile.cleanup()
