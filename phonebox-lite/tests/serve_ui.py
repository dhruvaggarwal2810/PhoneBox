from pathlib import Path
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from server import DashboardServer, WindowsStats
from renderer import DesktopRenderer
from media import Media

server = DashboardServer(("127.0.0.1", 8782), "a" * 64, WindowsStats())
server.pin = "123456"
profile = tempfile.TemporaryDirectory(prefix="phonebox-ui-")
server.renderer = DesktopRenderer(server.server_port, "a" * 64, profile.name)
server.media = Media()
try:
    server.serve_forever()
finally:
    server.server_close()
    profile.cleanup()
