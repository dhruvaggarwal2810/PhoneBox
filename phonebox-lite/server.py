"""Small, dependency-free Windows desk dashboard for older tablet browsers."""
import argparse
import base64
import ctypes
from ctypes import wintypes as wt
import hashlib
import hmac
import ipaddress
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import threading
import time
import html
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from http.cookies import SimpleCookie
from urllib.parse import urlencode, urlsplit
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parent


def local_addresses():
    addresses = []
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
            probe.connect(("192.0.2.1", 9))  # Select a route; UDP connect sends no packet.
            addresses.append(probe.getsockname()[0])
    except OSError:
        pass
    try:
        addresses.extend(socket.gethostbyname_ex(socket.gethostname())[2])
    except OSError:
        pass
    uniq = list(dict.fromkeys(a for a in addresses if a and not a.startswith("127.") and not a.startswith("169.254.")))
    def _is_virtual_subnet(ip):
        if not ip.startswith("172."):
            return False
        try:
            second = int(ip.split(".")[1])
            return 16 <= second <= 31
        except (ValueError, IndexError):
            return False
    lan_real = [a for a in uniq if not _is_virtual_subnet(a)]
    return lan_real if lan_real else uniq


class MemoryStatus(ctypes.Structure):
    _fields_ = [("length", wt.DWORD), ("load", wt.DWORD)] + [
        (name, ctypes.c_ulonglong) for name in
        ("total", "available", "page_total", "page_available", "virtual_total", "virtual_available", "extended")]


class InterfaceRow(ctypes.Structure):
    _fields_ = [("name", wt.WCHAR * 256)] + [
        (name, wt.DWORD) for name in ("index", "type", "mtu", "speed", "address_length")
    ] + [("address", ctypes.c_ubyte * 8)] + [
        (name, wt.DWORD) for name in (
            "admin", "operational", "last_change", "in_bytes", "in_unicast", "in_other",
            "in_discards", "in_errors", "in_unknown", "out_bytes", "out_unicast", "out_other",
            "out_discards", "out_errors", "out_queue", "description_length")
    ] + [("description", ctypes.c_ubyte * 256)]


class PowerStatus(ctypes.Structure):
    _fields_ = [
        ("ACLineStatus", wt.BYTE), ("BatteryFlag", wt.BYTE),
        ("BatteryLifePercent", wt.BYTE), ("SystemStatusFlag", wt.BYTE),
        ("BatteryLifeTime", wt.DWORD), ("BatteryFullLifeTime", wt.DWORD),
    ]


class WindowsStats:
    def __init__(self):
        if os.name != "nt":
            raise RuntimeError("This companion currently supports Windows only.")
        self.kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        self.ip = ctypes.WinDLL("iphlpapi", use_last_error=True)
        self.kernel.GetSystemTimes.argtypes = [ctypes.POINTER(wt.FILETIME)] * 3
        self.kernel.GetSystemTimes.restype = wt.BOOL
        self.kernel.GlobalMemoryStatusEx.argtypes = [ctypes.POINTER(MemoryStatus)]
        self.kernel.GlobalMemoryStatusEx.restype = wt.BOOL
        self.kernel.GetSystemPowerStatus.argtypes = [ctypes.POINTER(PowerStatus)]
        self.kernel.GetSystemPowerStatus.restype = wt.BOOL
        self.kernel.GetTickCount64.restype = ctypes.c_ulonglong
        self.ip.GetIfTable.argtypes = [ctypes.c_void_p, ctypes.POINTER(wt.ULONG), wt.BOOL]
        self.ip.GetIfTable.restype = wt.DWORD
        self.previous_cpu = None
        self.previous_network = {}
        self.previous_at = time.monotonic()
        self.disk = os.environ.get("SystemDrive", "C:") + "\\"

    def cpu(self):
        idle, kernel, user = wt.FILETIME(), wt.FILETIME(), wt.FILETIME()
        if not self.kernel.GetSystemTimes(ctypes.byref(idle), ctypes.byref(kernel), ctypes.byref(user)):
            return None
        def ticks(value):
            return (value.dwHighDateTime << 32) | value.dwLowDateTime
        current = ticks(idle), ticks(kernel) + ticks(user)
        previous, self.previous_cpu = self.previous_cpu, current
        if not previous or current[1] <= previous[1]:
            return None
        return round(max(0, min(100, 100 * (1 - (current[0] - previous[0]) / (current[1] - previous[1])))), 1)

    def network(self):
        size = wt.ULONG(0)
        self.ip.GetIfTable(None, ctypes.byref(size), False)
        if not size.value:
            return None, None
        buf = ctypes.create_string_buffer(size.value)
        if self.ip.GetIfTable(buf, ctypes.byref(size), False) != 0:
            return None, None
        count = wt.DWORD.from_buffer(buf).value
        now = time.monotonic()
        elapsed = max(0.01, now - self.previous_at)
        current, received, sent = {}, 0, 0
        compared = False
        for i in range(count):
            offset = ctypes.sizeof(wt.DWORD) + i * ctypes.sizeof(InterfaceRow)
            if offset + ctypes.sizeof(InterfaceRow) > len(buf):
                break
            row = InterfaceRow.from_buffer_copy(buf, offset)
            # Ethernet / Wi-Fi only: avoid counting VPN and virtual tunnel traffic twice.
            if row.type not in (6, 71) or row.operational != 5:
                continue
            description = bytes(row.description[:min(row.description_length, 256)]).decode("utf-8", "replace").lower()
            if any(word in description for word in ("virtual", "hyper-v", "vmware", "tap-windows")):
                continue
            current[row.index] = row.in_bytes, row.out_bytes
            old = self.previous_network.get(row.index)
            if old:
                # GetIfTable exposes 32-bit counters, so account for wrapping.
                received += (row.in_bytes - old[0]) % (1 << 32)
                sent += (row.out_bytes - old[1]) % (1 << 32)
                compared = True
        self.previous_network, self.previous_at = current, now
        return (round(received / elapsed), round(sent / elapsed)) if compared else (None, None)

    def power(self):
        ps = PowerStatus()
        if not self.kernel.GetSystemPowerStatus(ctypes.byref(ps)):
            return None
        has_battery = (ps.BatteryFlag & 128) == 0 and ps.BatteryLifePercent <= 100
        if not has_battery:
            return None
        return {
            "percent": int(ps.BatteryLifePercent),
            "charging": bool((ps.BatteryFlag & 8) or ps.ACLineStatus == 1),
            "ac": ps.ACLineStatus == 1,
        }

    def read(self):
        memory = MemoryStatus()
        memory.length = ctypes.sizeof(memory)
        memory_ok = self.kernel.GlobalMemoryStatusEx(ctypes.byref(memory))
        disk = shutil.disk_usage(self.disk)
        down, up = self.network()
        return {
            "host": socket.gethostname(), "at": int(time.time() * 1000), "cpu": self.cpu(),
            "memory": {"percent": memory.load, "used": memory.total - memory.available,
                       "total": memory.total} if memory_ok else None,
            "disk": {"name": self.disk[:2], "percent": round(disk.used * 100 / disk.total, 1),
                     "free": disk.free, "total": disk.total},
            "network": {"down": down, "up": up},
            "battery": self.power(),
            "uptimeSec": int(self.kernel.GetTickCount64() // 1000),
        }


def parse_lrc(lrc_text):
    lines = []
    offset_sec = 0.0
    ts_pat = re.compile(r"\[(\d+):(\d+(?:[.:]\d+)?)\]")
    word_pat = re.compile(r"<(\d+):(\d+(?:[.:]\d+)?)>\s*([^<]*)")
    off_pat = re.compile(r"^\[\s*offset\s*:\s*([+-]?\d+)\s*\]$", re.I)
    for raw in (lrc_text or "").splitlines():
        stripped = raw.strip()
        if not stripped:
            continue
        off_match = off_pat.match(stripped)
        if off_match:
            offset_sec = int(off_match.group(1)) / 1000.0
            continue
        matches = list(ts_pat.finditer(stripped))
        if not matches:
            continue
        # Only consume leading timestamp group(s), e.g. [00:12.34][01:02.50]Text
        leading = []
        pos = 0
        for m in matches:
            if m.start() != pos:
                break
            leading.append(m)
            pos = m.end()
        if not leading:
            continue
        body = stripped[pos:].strip()
        if not body:
            continue
        words = None
        if "<" in body:
            w_matches = list(word_pat.finditer(body))
            if w_matches:
                words = []
                for wm in w_matches:
                    w_sec = max(0.0, int(wm.group(1)) * 60 + float(wm.group(2).replace(":", ".")) + offset_sec)
                    w_txt = wm.group(3)
                    if w_txt.strip():
                        words.append({"time": round(w_sec, 2), "text": w_txt})
                body = word_pat.sub(lambda m: m.group(3), body).strip()
        if not body:
            continue
        for m in leading:
            sec = max(0.0, int(m.group(1)) * 60 + float(m.group(2).replace(":", ".")) + offset_sec)
            entry = {"time": round(sec, 2), "text": body}
            if words:
                entry["words"] = words
            lines.append(entry)
    lines.sort(key=lambda item: item["time"])
    return lines


def clean_track_query(title, artist):
    clean = re.sub(r"\s*[\(\[](?:official|lyrics?|lyrical|music\s*video|full\s*(?:video|audio|song)|audio|hd|4k|visualizer|live|video\s*album|feat\.?|ft\.?)[^\)\]]*[\)\]]", "", title or "", flags=re.I)
    clean = re.sub(r"\s*-\s*(?:remaster(?:ed)?|radio\s*edit|single\s*version|explicit|clean).*$", "", clean, flags=re.I)
    clean = re.sub(r"\s*\|.*$", "", clean).strip()
    clean_artist = re.sub(r"\s*[—–]\s*.*$", "", artist or "").strip()
    clean_artist = re.sub(r"\s*(?:[-—–]\s*)?(?:vevo|official|topic)\s*$", "", clean_artist, flags=re.I).strip()
    if " - " in clean:
        left, right = clean.split(" - ", 1)
        if left.strip() and right.strip():
            return right.strip(), left.strip()
    return clean.strip(), clean_artist


ZODIAC_SIGNS = [
    {"id": "aries", "name": "Aries", "symbol": "\u2648", "dates": "Mar 21 - Apr 19", "element": "Fire", "planet": "Mars"},
    {"id": "taurus", "name": "Taurus", "symbol": "\u2649", "dates": "Apr 20 - May 20", "element": "Earth", "planet": "Venus"},
    {"id": "gemini", "name": "Gemini", "symbol": "\u264A", "dates": "May 21 - Jun 20", "element": "Air", "planet": "Mercury"},
    {"id": "cancer", "name": "Cancer", "symbol": "\u264B", "dates": "Jun 21 - Jul 22", "element": "Water", "planet": "Moon"},
    {"id": "leo", "name": "Leo", "symbol": "\u264C", "dates": "Jul 23 - Aug 22", "element": "Fire", "planet": "Sun"},
    {"id": "virgo", "name": "Virgo", "symbol": "\u264D", "dates": "Aug 23 - Sep 22", "element": "Earth", "planet": "Mercury"},
    {"id": "libra", "name": "Libra", "symbol": "\u264E", "dates": "Sep 23 - Oct 22", "element": "Air", "planet": "Venus"},
    {"id": "scorpio", "name": "Scorpio", "symbol": "\u264F", "dates": "Oct 23 - Nov 21", "element": "Water", "planet": "Pluto"},
    {"id": "sagittarius", "name": "Sagittarius", "symbol": "\u2650", "dates": "Nov 22 - Dec 21", "element": "Fire", "planet": "Jupiter"},
    {"id": "capricorn", "name": "Capricorn", "symbol": "\u2651", "dates": "Dec 22 - Jan 19", "element": "Earth", "planet": "Saturn"},
    {"id": "aquarius", "name": "Aquarius", "symbol": "\u2652", "dates": "Jan 20 - Feb 18", "element": "Air", "planet": "Uranus"},
    {"id": "pisces", "name": "Pisces", "symbol": "\u2653", "dates": "Feb 19 - Mar 20", "element": "Water", "planet": "Neptune"},
]
ZODIAC_MAP = {z["id"]: z for z in ZODIAC_SIGNS}
HOROSCOPE_MOODS = ("Focused", "Radiant", "Calm", "Inspired", "Confident", "Curious", "Balanced", "Driven")
HOROSCOPE_COLORS = ("Midnight Blue", "Warm Amber", "Emerald", "Coral Rose", "Silver Mist", "Gold", "Violet", "Teal")
HOROSCOPE_OPENERS = (
    "Clarity arrives early today when you focus on one priority instead of scattering attention.",
    "Steady momentum favors thoughtful conversations and wrapping up unfinished details.",
    "Your intuition is especially sharp right now; trust calm observation before rushing a decision.",
    "Creative energy rises through the afternoon, opening an easy path for fresh ideas.",
    "A grounded pace helps you turn a small opportunity into measurable progress today.",
    "Warmth in personal exchanges softens tension and brings helpful alignment around shared plans.",
)
HOROSCOPE_MIDDLES = (
    "Keep an eye on timing in work or study blocks: short focused intervals will outperform marathon effort.",
    "Someone nearby appreciates directness paired with patience, making collaboration unexpectedly smooth.",
    "Financial or practical choices reward a second look at the details before committing.",
    "Stepping back briefly from noise resets your perspective and highlights what genuinely deserves your energy.",
    "Organizing your desk or schedule mid-day clears mental clutter and restores easy confidence.",
    "Let curiosity guide a new approach instead of forcing an old routine that feels heavy.",
)
HOROSCOPE_CLOSINGS = (
    "Unwind in the evening with music or quiet rest so tomorrow begins refreshed.",
    "End the day celebrating one concrete win rather than chasing perfection.",
    "Good news or a warm message arrives best when you keep your evening unhurried.",
    "Protect your sleep window tonight; steady energy carries forward into the week.",
)


def normalize_zodiac_sign(sign):
    s = re.sub(r"[^a-z]", "", str(sign or "").lower())
    return s if s in ZODIAC_MAP else "scorpio"


def build_daily_horoscope_payload(sign, live_text="", source="daily-offline", date_key=None):
    sign = normalize_zodiac_sign(sign)
    meta = ZODIAC_MAP[sign]
    today_key = date_key or time.strftime("%Y-%m-%d")
    seed_bytes = hashlib.sha256((today_key + "|" + sign).encode("utf-8")).digest()
    seed = int.from_bytes(seed_bytes[:8], "big")
    love = 70 + (seed % 29)
    career = 72 + ((seed >> 7) % 27)
    wellness = 71 + ((seed >> 14) % 28)
    lucky_num = 1 + ((seed >> 21) % 99)
    lucky_color = HOROSCOPE_COLORS[(seed >> 29) % len(HOROSCOPE_COLORS)]
    mood = HOROSCOPE_MOODS[(seed >> 35) % len(HOROSCOPE_MOODS)]
    fallback_text = " ".join([
        HOROSCOPE_OPENERS[seed % len(HOROSCOPE_OPENERS)],
        HOROSCOPE_MIDDLES[(seed >> 9) % len(HOROSCOPE_MIDDLES)],
        HOROSCOPE_CLOSINGS[(seed >> 19) % len(HOROSCOPE_CLOSINGS)],
    ])
    text = (live_text or "").strip() or fallback_text
    return {
        "available": True,
        "sign": sign,
        "name": meta["name"],
        "symbol": meta["symbol"],
        "dates": meta["dates"],
        "element": meta["element"],
        "planet": meta["planet"],
        "dateKey": today_key,
        "date": time.strftime("%A, %b %d").replace(" 0", " "),
        "horoscope": text,
        "love": love,
        "career": career,
        "wellness": wellness,
        "luckyNumber": lucky_num,
        "luckyColor": lucky_color,
        "mood": mood,
        "birthdate": "28 Oct" if sign == "scorpio" else "",
        "source": source if live_text else "daily-offline",
        "updatedAt": int(time.time() * 1000),
    }


def fetch_daily_horoscope(sign):
    sign = normalize_zodiac_sign(sign)
    headers = {"User-Agent": "PhoneBoxLite/1.0"}
    url = "https://horoscope-app-api.vercel.app/api/v1/get-horoscope/daily?" + urlencode({"sign": sign, "day": "TODAY"})
    try:
        with urlopen(Request(url, headers=headers), timeout=2.5) as resp:
            raw = json.loads(resp.read().decode("utf-8"))
        data = raw.get("data") if isinstance(raw, dict) else None
        text = str((data or {}).get("horoscope") or (data or {}).get("horoscope_data") or "").strip()
        if text:
            return build_daily_horoscope_payload(sign, live_text=text, source="live")
    except Exception:
        pass
    return build_daily_horoscope_payload(sign, live_text="", source="daily-offline")


def weather_label(code):
    if code == 0:
        return "Clear"
    if code in (1, 2, 3):
        return "Partly Cloudy"
    if code in (45, 48):
        return "Foggy"
    if code in (51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82):
        return "Rain"
    if code in (71, 73, 75, 77, 85, 86):
        return "Snow"
    if code in (95, 96, 99):
        return "Thunderstorm"
    return "Cloudy"


def fetch_weather_data(city_override=None):
    headers = {"User-Agent": "PhoneBoxLite/1.0"}
    lat = lon = None
    city = (city_override or "").strip()
    try:
        if city:
            url = "https://geocoding-api.open-meteo.com/v1/search?" + urlencode({"name": city, "count": 1})
            with urlopen(Request(url, headers=headers), timeout=4) as resp:
                geo = json.loads(resp.read().decode("utf-8"))
                results = geo.get("results") or []
                if results:
                    lat, lon = results[0].get("latitude"), results[0].get("longitude")
                    city = results[0].get("name") or city
        if lat is None or lon is None:
            with urlopen(Request("http://ip-api.com/json/?fields=status,city,lat,lon", headers=headers), timeout=4) as resp:
                geo = json.loads(resp.read().decode("utf-8"))
                if geo.get("status") == "success":
                    lat, lon = geo.get("lat"), geo.get("lon")
                    city = city or geo.get("city") or ""
        if lat is None or lon is None:
            return {"available": False}
        url = "https://api.open-meteo.com/v1/forecast?" + urlencode({
            "latitude": lat, "longitude": lon,
            "current": "temperature_2m,relative_humidity_2m,weather_code,wind_speed_10m,visibility",
            "daily": "sunrise,sunset,temperature_2m_max,temperature_2m_min,weather_code",
            "forecast_days": 4, "timezone": "auto"
        })
        with urlopen(Request(url, headers=headers), timeout=4) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        cur = data.get("current") or {}
        daily = data.get("daily") or {}
        sunrise = ((daily.get("sunrise") or [""])[0] or "").split("T")[-1][:5]
        sunset = ((daily.get("sunset") or [""])[0] or "").split("T")[-1][:5]
        highs = daily.get("temperature_2m_max") or []
        lows = daily.get("temperature_2m_min") or []
        dates = daily.get("time") or []
        codes = daily.get("weather_code") or []
        forecast = []
        for i in range(min(4, len(dates))):
            forecast.append({
                "date": dates[i],
                "high": round(highs[i]) if i < len(highs) and highs[i] is not None else None,
                "low": round(lows[i]) if i < len(lows) and lows[i] is not None else None,
                "condition": weather_label(codes[i]) if i < len(codes) else "",
            })
        vis = cur.get("visibility")
        return {
            "available": True,
            "city": city,
            "temp": round(cur["temperature_2m"]) if cur.get("temperature_2m") is not None else None,
            "high": round(highs[0]) if highs and highs[0] is not None else None,
            "low": round(lows[0]) if lows and lows[0] is not None else None,
            "humidity": round(cur["relative_humidity_2m"]) if cur.get("relative_humidity_2m") is not None else None,
            "wind": round(cur["wind_speed_10m"]) if cur.get("wind_speed_10m") is not None else None,
            "visibilityKm": round(vis / 1000) if isinstance(vis, (int, float)) else None,
            "condition": weather_label(cur.get("weather_code")),
            "sunrise": sunrise,
            "sunset": sunset,
            "forecast": forecast,
            "updatedAt": int(time.time() * 1000),
        }
    except Exception:
        return {"available": False}


def fetch_lrclib(title, artist, album="", duration=None):
    track, author = clean_track_query(title, artist)
    if not track:
        return {"available": False, "synced": [], "plain": ""}
    headers = {"User-Agent": "PhoneBoxLite/1.0"}
    candidates = []
    try:
        if author:
            params = {"track_name": track, "artist_name": author}
            if album:
                params["album_name"] = str(album).strip()
            if isinstance(duration, (int, float)) and duration > 0:
                params["duration"] = int(round(duration))
            url = "https://lrclib.net/api/get?" + urlencode(params)
            with urlopen(Request(url, headers=headers), timeout=4) as resp:
                got = json.loads(resp.read().decode("utf-8"))
                if isinstance(got, dict):
                    candidates.append(got)
    except Exception:
        pass
    has_synced = any(isinstance(c, dict) and c.get("syncedLyrics") for c in candidates)
    if not has_synced:
        primary_artist = re.split(r"\s*(?:,|&|feat\.?|ft\.?|×|x)\s*", author, maxsplit=1, flags=re.I)[0].strip() if author else ""
        for q_str in dict.fromkeys([(track + " " + author).strip(), (track + " " + primary_artist).strip(), track]):
            if not q_str:
                continue
            try:
                url = "https://lrclib.net/api/search?" + urlencode({"q": q_str})
                with urlopen(Request(url, headers=headers), timeout=4) as resp:
                    results = json.loads(resp.read().decode("utf-8"))
                    if isinstance(results, list):
                        candidates.extend([c for c in results[:8] if isinstance(c, dict)])
                        if any(c.get("syncedLyrics") for c in candidates):
                            break
            except Exception:
                pass
    def score(c):
        synced_ok = 1 if c.get("syncedLyrics") else 0
        plain_ok = 1 if c.get("plainLyrics") else 0
        dur_diff = abs(float(c.get("duration") or 0) - float(duration)) if (isinstance(duration, (int, float)) and duration > 0 and c.get("duration")) else 0.0
        return (synced_ok, plain_ok, -dur_diff)
    usable = [c for c in candidates if isinstance(c, dict) and (c.get("syncedLyrics") or c.get("plainLyrics"))]
    if not usable:
        return {"available": False, "synced": [], "plain": ""}
    best = max(usable, key=score)
    synced = parse_lrc(best.get("syncedLyrics") or "")
    plain = (best.get("plainLyrics") or "").strip()
    return {"available": bool(synced or plain), "synced": synced, "plain": plain}


WALLPAPER_CATALOG = [
    {"id": "unsplash-starry-alp", "name": "Unsplash Starry Alpine Night", "category": "Unsplash", "url": "/wallpapers/unsplash-starry-alp.jpg"},
    {"id": "unsplash-yosemite", "name": "Unsplash Yosemite Sunset", "category": "Unsplash", "url": "/wallpapers/unsplash-yosemite.jpg"},
    {"id": "unsplash-lake-dusk", "name": "Unsplash Mountain Lake Dusk", "category": "Unsplash", "url": "/wallpapers/unsplash-lake-dusk.jpg"},
    {"id": "unsplash-mist-ridge", "name": "Unsplash Misty Ridge", "category": "Unsplash", "url": "/wallpapers/unsplash-mist-ridge.jpg"},
    {"id": "unsplash-ocean-silk", "name": "Unsplash Ocean Horizon", "category": "Unsplash", "url": "/wallpapers/unsplash-ocean-silk.jpg"},
    {"id": "unsplash-pastel-mesh", "name": "Unsplash Pastel Gradient", "category": "Unsplash", "url": "/wallpapers/unsplash-pastel-mesh.jpg"},
    {"id": "unsplash-emerald-valley", "name": "Unsplash Emerald Valley", "category": "Unsplash", "url": "/wallpapers/unsplash-emerald-valley.jpg"},
    {"id": "unsplash-alpine-peak", "name": "Unsplash Alpine Peaks", "category": "Unsplash", "url": "/wallpapers/unsplash-alpine-peak.jpg"},
    {"id": "preset-city-night", "name": "City Skyline Night", "category": "City at night", "url": "/wallpapers/preset-city-night.jpg"},
    {"id": "preset-photo-warm", "name": "Warm Botanical Portrait", "category": "Warm interiors", "url": "/wallpapers/preset-photo-warm.jpg"},
    {"id": "preset-sky-clouds", "name": "Daytime Cerulean Sky", "category": "Clouds", "url": "/wallpapers/preset-sky-clouds.jpg"},
    {"id": "preset-liquid-bg", "name": "Flowing Pastel Glass", "category": "Glass", "url": "/wallpapers/preset-liquid-bg.jpg"},
    {"id": "warm-roses", "name": "Sunlight & Roses", "category": "Flowers", "url": "/wallpapers/warm-roses.jpg"},
    {"id": "sunlit-flowers", "name": "Sunlit Wall Blooms", "category": "Flowers", "url": "/wallpapers/sunlit-flowers.jpg"},
    {"id": "minimal-beige", "name": "Minimal Warm Wall", "category": "Minimal", "url": "/wallpapers/minimal-beige.jpg"},
    {"id": "botanical-shadows", "name": "Botanical Shadows", "category": "Nature", "url": "/wallpapers/botanical-shadows.jpg"},
    {"id": "orange-gradient", "name": "Warm Amber Gradient", "category": "Abstract", "url": "/wallpapers/orange-gradient.jpg"},
    {"id": "fluid-glass", "name": "Fluid Prism Glass", "category": "Glass", "url": "/wallpapers/fluid-glass.jpg"},
    {"id": "blue-clouds", "name": "Bright Horizon Clouds", "category": "Clouds", "url": "/wallpapers/blue-clouds.jpg"},
    {"id": "sunset-clouds", "name": "Golden Sunset Clouds", "category": "Clouds", "url": "/wallpapers/sunset-clouds.jpg"},
    {"id": "pastel-clouds", "name": "Pastel Dusk Sky", "category": "Clouds", "url": "/wallpapers/pastel-clouds.jpg"},
    {"id": "mountain-sky", "name": "Alpine Peak Sky", "category": "Mountains", "url": "/wallpapers/mountain-sky.jpg"},
    {"id": "ocean-waves", "name": "Deep Ocean Surf", "category": "Ocean", "url": "/wallpapers/ocean-waves.jpg"},
    {"id": "city-night-hd", "name": "Illuminated Metropolis", "category": "Architecture", "url": "/wallpapers/city-night-hd.jpg"},
    {"id": "city-bw", "name": "Monochrome Skyline", "category": "Architecture", "url": "/wallpapers/city-bw.jpg"},
    {"id": "autumn-seasonal", "name": "Golden Autumn Foliage", "category": "Seasonal", "url": "/wallpapers/autumn-seasonal.jpg"},
    {"id": "cherry-blossoms", "name": "Sakura Morning Sky", "category": "Flowers", "url": "/wallpapers/cherry-blossoms.jpg"},
    {"id": "obsidian-glass", "name": "Iridescent Obsidian Glass", "category": "Glass", "url": "/wallpapers/obsidian-glass.jpg"},
    {"id": "aurora-night", "name": "Northern Aurora Peaks", "category": "Nature", "url": "/wallpapers/aurora-night.jpg"},
    {"id": "desert-dunes", "name": "Golden Desert Dunes", "category": "Nature", "url": "/wallpapers/desert-dunes.jpg"},
    {"id": "misty-forest", "name": "Nordic Forest Mist", "category": "Nature", "url": "/wallpapers/misty-forest.jpg"},
    {"id": "terracotta-arch", "name": "Sunlit Terracotta Arch", "category": "Architecture", "url": "/wallpapers/terracotta-arch.jpg"},
    {"id": "ocean-twilight", "name": "Twilight Ocean Horizon", "category": "Ocean", "url": "/wallpapers/ocean-twilight.jpg"},
    {"id": "starry-galaxy", "name": "Deep Space Starlight", "category": "Abstract", "url": "/wallpapers/starry-galaxy.jpg"},
    {"id": "cozy-evening", "name": "Cozy Evening Interior", "category": "Warm interiors", "url": "/wallpapers/cozy-evening.jpg"},
    {"id": "lavender-horizon", "name": "Lavender Dusk Mist", "category": "Minimal", "url": "/wallpapers/lavender-horizon.jpg"},
    {"id": "midnight-peaks", "name": "Midnight Alpine Ridge", "category": "Mountains", "url": "/wallpapers/midnight-peaks.jpg"},
    {"id": "minimal-sage", "name": "Minimal Sage Texture", "category": "Minimal", "url": "/wallpapers/minimal-sage.jpg"},
    {"id": "studio-glass-ribbons", "name": "Studio Frosted Glass", "category": "Glass", "url": "/wallpapers/studio-glass-ribbons.jpg"},
    {"id": "bigsur-coast", "name": "Big Sur Turquoise Coast", "category": "Ocean", "url": "/wallpapers/bigsur-coast.jpg"},
    {"id": 'alpine-sunrise', "name": "Alpine Mirror Sunrise", "category": "Mountains", "url": "/wallpapers/alpine-sunrise.jpg"},
    {"id": "golden-dahlias", "name": "Golden Hour Dahlias", "category": "Flowers", "url": "/wallpapers/golden-dahlias.jpg"},
    {"id": "sakura-kyoto-spring", "name": "Kyoto Cherry Blossoms", "category": "Flowers", "url": "/wallpapers/sakura-kyoto-spring.jpg"},
    {"id": "redwood-forest-rays", "name": "Redwood Sunbeams", "category": "Nature", "url": "/wallpapers/redwood-forest-rays.jpg"},
    {"id": "milkyway-stars-night", "name": "Milky Way Night Sky", "category": "Abstract", "url": "/wallpapers/milkyway-stars-night.jpg"},
    {"id": "kyoto-lantern-dusk", "name": "Kyoto Lantern Street", "category": "City at night", "url": "/wallpapers/kyoto-lantern-dusk.jpg"},
    {"id": "emerald-fjord-mist", "name": "Norwegian Fjord Mist", "category": "Mountains", "url": "/wallpapers/emerald-fjord-mist.jpg"},
    {"id": "turquoise-cove-surf", "name": "Turquoise Bay Surf", "category": "Ocean", "url": "/wallpapers/turquoise-cove-surf.jpg"},
    {"id": "lavender-field-sunset", "name": "Lavender Dusk Field", "category": "Flowers", "url": "/wallpapers/lavender-field-sunset.jpg"},
]

DEFAULT_WIDGETS = [
    {"id": "clock", "size": "medium", "visible": True},
    {"id": "weather", "size": "small", "visible": True},
    {"id": "calendar", "size": "small", "visible": True},
    {"id": "music", "size": "medium", "visible": True},
    {"id": "photos", "size": "medium", "visible": True},
    {"id": "cpu", "size": "small", "visible": True},
    {"id": "memory", "size": "small", "visible": True},
    {"id": "storage", "size": "small", "visible": True},
    {"id": "network", "size": "small", "visible": True},
    {"id": "focus", "size": "small", "visible": True},
    {"id": "shortcuts", "size": "medium", "visible": True},
    {"id": "battery", "size": "small", "visible": False},
    {"id": "worldclock", "size": "medium", "visible": False},
    {"id": "notes", "size": "medium", "visible": False},
    {"id": "checklist", "size": "medium", "visible": False},
    {"id": "stopwatch", "size": "small", "visible": False},
    {"id": "lyrics", "size": "medium", "visible": False},
]


def default_user_preferences():
    return {
        "schemaVersion": 2,
        "theme": "",
        "layout": "desk",
        "widgets": [dict(w) for w in DEFAULT_WIDGETS],
        "clock": {
            "face": "orange", "style": "sf", "weight": "bold", "size": "large",
            "position": "center", "timeFormat": "12", "showDate": True,
            "showSeconds": False, "showAmPm": False, "timezone": "local",
            "dynamicDayPhase": False, "nightSchedule": "22:00-07:00",
            "nightTint": "warm", "textColor": "", "bgColor": "",
            "worldCities": ["New Delhi", "London", "Tokyo", "New York"],
        },
        "music": {
            "layout": "split", "autoLyrics": True, "lyricSize": "large",
            "lyricOffset": 2.75, "visualizer": "bars", "autoMusicMode": False,
        },
        "horoscope": {"sign": "scorpio", "birthdate": "28/10/2026"},
        "routines": {
            "morning": {"enabled": False, "start": "06:30", "view": "clock", "face": "sky", "theme": "cream"},
            "work": {"enabled": False, "start": "09:30", "view": "home", "face": "hub", "theme": ""},
            "music": {"enabled": False, "view": "music"},
            "evening": {"enabled": False, "start": "18:30", "view": "photos", "theme": "warm"},
            "night": {"enabled": False, "start": "22:30", "view": "clock", "face": "night", "theme": "midnight"},
        },
        "performance": {
            "tier": "performance", "hideDelay": 5, "reducedMotion": False,
            "highContrast": False, "largeText": False, "dimLevel": 0,
        },
        "favorites": [],
        "nightWallpaper": "",
        "dayWallpaper": "",
        "customShortcuts": {},
    }


def deep_merge(base, patch):
    result = dict(base)
    for k, v in (patch or {}).items():
        if isinstance(v, dict) and isinstance(result.get(k), dict):
            result[k] = deep_merge(result[k], v)
        else:
            result[k] = v
    return result


class DashboardServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = (os.name != "nt")

    def server_bind(self):
        if os.name == "nt" and hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            try:
                self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
            except OSError:
                pass
        super().server_bind()

    def __init__(self, address, token, stats=None, renderer_factory=None):
        super().__init__(address, Handler)
        self.token = token
        self.pin = "%06d" % secrets.randbelow(1000000)
        self.pin_expires = time.monotonic() + 15 * 60
        self.pair_lock = threading.Lock()
        self.pair_attempts = {}
        self.allowed_hosts = {"127.0.0.1", "localhost", *local_addresses()}
        self.stats = stats
        self.renderer = None
        self.renderer_factory = renderer_factory
        self.renderer_lock = threading.Lock()
        self._closing_thread = None
        self.media = None
        self.lyrics_cache = {}
        self.lyrics_misses = {}
        self.lyrics_lock = threading.Lock()
        self.art_cache = {}
        self.art_misses = {}
        self.art_fetching = set()
        self.art_lock = threading.Lock()
        self._file_cache = {}
        self._file_cache_lock = threading.Lock()
        self.photo_dir = ROOT / ".local"
        self.album_dir = self.photo_dir / "album"
        self.notes_file = self.photo_dir / "notes.json"
        self.settings_file = self.photo_dir / "settings.json"
        self.productivity_file = self.photo_dir / "productivity.json"
        self.horoscope_file = self.photo_dir / "horoscope_cache.json"
        self.horoscope_lock = threading.Lock()
        self.horoscope_fetching = set()
        self.settings_lock = threading.RLock()
        self.weather_data = {"available": False}
        self.weather_at = 0.0
        self.weather_fetching = False
        self.weather_lock = threading.Lock()
        self.notes_lock = threading.Lock()
        self.focus_lock = threading.Lock()
        self.productivity_lock = threading.Lock()
        self.focus_file = self.photo_dir / "focus.json"
        self.view_lock = threading.Lock()
        self.display_view = None
        self.last_client_at = 0.0
        self.last_frame_req = 0.0
        self.client_screen = "clock"
        self.client_perf = "balanced"
        self.native_bridge = None
        self.wallpaper_dir = ROOT / "static" / "wallpapers"
        self.wallpaper_catalog = WALLPAPER_CATALOG
        self.state = None
        self.state_lock = threading.Lock()
        self.stop_sampling = threading.Event()
        if stats:
            self.sampler = threading.Thread(target=self.sample, daemon=True)
            self.sampler.start()
            self.refresh_weather()

    def touch_client(self, is_frame=False, screen=None, perf=None):
        now = time.monotonic()
        self.last_client_at = now
        if screen:
            self.client_screen = screen
        if perf:
            self.client_perf = perf
        if is_frame:
            self.last_frame_req = now

    def ensure_renderer(self):
        closing = None
        with self.renderer_lock:
            closing = self._closing_thread
        if closing and closing.is_alive():
            closing.join(timeout=6.0)
        with self.renderer_lock:
            if self.renderer is None and self.renderer_factory is not None:
                self.renderer = self.renderer_factory()
            if self.renderer:
                self.renderer.set_paused(False)
            return self.renderer

    def release_renderer(self):
        with self.renderer_lock:
            if self.renderer is not None and self.renderer_factory is not None:
                old = self.renderer
                self.renderer = None
                t = threading.Thread(target=old.close, daemon=True)
                self._closing_thread = t
                t.start()
            elif self.renderer is not None:
                self.renderer.set_paused(True)

    def get_lyrics_cached(self, title, artist, album="", duration=None):
        cache_key = title + "|" + artist
        now_mono = time.monotonic()
        with self.lyrics_lock:
            cached = self.lyrics_cache.get(cache_key)
            missed_at = self.lyrics_misses.get(cache_key, 0.0)
        if cached is None and now_mono - missed_at < 120.0:
            cached = {"available": False, "synced": [], "plain": ""}
        if cached is None:
            cached = fetch_lrclib(title, artist, album=album, duration=duration)
            with self.lyrics_lock:
                if len(self.lyrics_cache) >= 64:
                    self.lyrics_cache.clear()
                if cached.get("available"):
                    self.lyrics_cache[cache_key] = cached
                    self.lyrics_misses.pop(cache_key, None)
                else:
                    if len(self.lyrics_misses) >= 64:
                        self.lyrics_misses.clear()
                    self.lyrics_misses[cache_key] = time.monotonic()
        return dict(cached, key=cache_key)

    def _fetch_fallback_art_worker(self, key, title, artist, album):
        try:
            track, author = clean_track_query(title, artist)
            q = ((track + " " + author).strip() or (title + " " + artist).strip())[:120]
            headers = {"User-Agent": "PhoneBoxLite/1.0"}
            art_bytes, art_ctype = None, "image/jpeg"
            if q:
                # 1. iTunes Search API (reliable 600x600 official cover art)
                try:
                    u = "https://itunes.apple.com/search?" + urlencode({"term": q, "media": "music", "entity": "song", "limit": 3})
                    with urlopen(Request(u, headers=headers), timeout=5) as resp:
                        it = json.loads(resp.read().decode("utf-8"))
                    for r in (it.get("results") or []):
                        a_url = str(r.get("artworkUrl100") or "").replace("100x100bb", "600x600bb")
                        if a_url.startswith("http"):
                            with urlopen(Request(a_url, headers=headers), timeout=5) as ir:
                                data = ir.read(1500000)
                            if len(data) > 512:
                                art_bytes = data
                                art_ctype = "image/png" if data.startswith(b"\x89PNG\r\n\x1a\n") else "image/jpeg"
                                break
                except Exception:
                    pass
                # 2. Deezer Search API fallback if iTunes returned empty
                if not art_bytes:
                    try:
                        u = "https://api.deezer.com/search?" + urlencode({"q": q, "limit": 3})
                        with urlopen(Request(u, headers=headers), timeout=5) as resp:
                            dz = json.loads(resp.read().decode("utf-8"))
                        for r in (dz.get("data") or []):
                            alb = r.get("album") or {}
                            a_url = str(alb.get("cover_big") or alb.get("cover_medium") or "")
                            if a_url.startswith("http"):
                                with urlopen(Request(a_url, headers=headers), timeout=5) as ir:
                                    data = ir.read(1500000)
                                if len(data) > 512:
                                    art_bytes = data
                                    art_ctype = "image/png" if data.startswith(b"\x89PNG\r\n\x1a\n") else "image/jpeg"
                                    break
                    except Exception:
                        pass
            with self.art_lock:
                if art_bytes:
                    if len(self.art_cache) >= 48:
                        self.art_cache.clear()
                    etag = "fb-" + hashlib.sha256(art_bytes).hexdigest()[:10]
                    self.art_cache[key] = (art_bytes, art_ctype, etag)
                    self.art_misses.pop(key, None)
                else:
                    if len(self.art_misses) >= 64:
                        self.art_misses.clear()
                    self.art_misses[key] = time.monotonic()
        finally:
            with self.art_lock:
                self.art_fetching.discard(key)

    def get_fallback_art_cached(self, title, artist, album="", trigger_fetch=True):
        title_s = (title or "").strip()
        if not title_s or title_s == "Nothing playing":
            return None
        key = title_s + "|" + (artist or "").strip()
        now_m = time.monotonic()
        with self.art_lock:
            hit = self.art_cache.get(key)
            if hit:
                return hit
            missed_at = self.art_misses.get(key, 0.0)
            if now_m - missed_at < 180.0 or key in self.art_fetching:
                return None
            if trigger_fetch:
                self.art_fetching.add(key)
                threading.Thread(target=self._fetch_fallback_art_worker, args=(key, title_s, artist or "", album or ""), daemon=True).start()
        return None

    def enrich_media(self, raw_media, strip_b64=True):
        media = dict(raw_media) if raw_media else {"available": False}
        art = media.pop("artwork", "") if strip_b64 else (media.get("artwork") or "")
        if isinstance(art, str) and art.startswith("data:image/"):
            art_id = hashlib.sha256((media.get("title", "") + "|" + media.get("artist", "") + "|" + art[:192]).encode("utf-8", "replace")).hexdigest()[:12]
            if strip_b64:
                media["artId"] = art_id
            else:
                media["artwork"] = "/api/media/art?id=" + art_id
        elif media.get("available"):
            fb = self.get_fallback_art_cached(media.get("title", ""), media.get("artist", ""), media.get("album", ""), trigger_fetch=True)
            if fb:
                art_id = fb[2]
                if strip_b64:
                    media["artId"] = art_id
                else:
                    media["artwork"] = "/api/media/art?id=" + art_id
        return media

    def _mtime_ns(self, path):
        try:
            return path.stat().st_mtime_ns
        except OSError:
            return None

    def ui_version(self):
        h = self._mtime_ns(ROOT / "static" / "viewer.html") or 0
        j = self._mtime_ns(ROOT / "static" / "viewer.js") or 0
        return "%s-%s" % (h, j)

    def load_settings(self):
        mtime = self._mtime_ns(self.settings_file)
        cache_key = ("settings", str(self.settings_file))
        with self._file_cache_lock:
            hit = self._file_cache.get(cache_key)
            if hit and hit[0] == mtime:
                return json.loads(json.dumps(hit[1]))
        try:
            data = json.loads(self.settings_file.read_text(encoding="utf-8"))
            if not isinstance(data, dict):
                return {}
            # Preserve all legacy fields; migrate cleanly without touching disk unless saved.
            migrated = deep_merge(default_user_preferences(), data)
            if data.get("schemaVersion") != 2:
                migrated["schemaVersion"] = 2
            res = migrated
        except (OSError, ValueError):
            res = default_user_preferences()
        with self._file_cache_lock:
            self._file_cache[cache_key] = (mtime, json.loads(json.dumps(res)))
        return res

    def save_settings(self, patch):
        with self.settings_lock:
            self.photo_dir.mkdir(parents=True, exist_ok=True)
            current = self.load_settings()
            merged = deep_merge(current, patch)
            merged["schemaVersion"] = 2
            temporary = self.settings_file.with_suffix(".tmp")
            temporary.write_text(json.dumps(merged), encoding="utf-8")
            os.replace(temporary, self.settings_file)
            return merged

    def reset_appearance_settings(self):
        with self.settings_lock:
            current = self.load_settings()
            fresh = default_user_preferences()
            for preserved in ("city", "photo", "customShortcuts", "favorites", "horoscope"):
                if preserved in current:
                    fresh[preserved] = current[preserved]
            self.photo_dir.mkdir(parents=True, exist_ok=True)
            temporary = self.settings_file.with_suffix(".tmp")
            temporary.write_text(json.dumps(fresh), encoding="utf-8")
            os.replace(temporary, self.settings_file)
            return fresh

    def photo_options(self):
        defaults = {"mode": "auto", "interval": 30, "x": 50, "y": 50, "clock": "top", "shade": 15}
        values = self.load_settings().get("photo", {})
        if isinstance(values, dict):
            defaults.update({k: v for k, v in values.items() if k in defaults})
        return defaults

    def refresh_weather(self, force=False):
        with self.weather_lock:
            now = time.monotonic()
            if self.weather_fetching or (not force and self.weather_at and now - self.weather_at < 900):
                return
            self.weather_fetching = True
        def worker():
            try:
                city = self.load_settings().get("city")
                data = fetch_weather_data(city)
                with self.weather_lock:
                    if data.get("available") or not self.weather_data.get("available"):
                        self.weather_data = data
                    self.weather_at = time.monotonic()
            finally:
                with self.weather_lock:
                    self.weather_fetching = False
        threading.Thread(target=worker, daemon=True).start()

    def current_weather(self):
        self.refresh_weather(force=False)
        with self.weather_lock:
            return dict(self.weather_data)

    def _horoscope_cache_path(self):
        if self.photo_dir != ROOT / ".local":
            return self.photo_dir / "horoscope_cache.json"
        return self.horoscope_file

    def _read_horoscope_cache(self):
        path = self._horoscope_cache_path()
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            return data if isinstance(data, dict) else {}
        except (OSError, ValueError):
            return {}

    def _write_horoscope_cache(self, cache_obj):
        path = self._horoscope_cache_path()
        try:
            path.parent.mkdir(parents=True, exist_ok=True)
            tmp = path.with_suffix(".tmp")
            tmp.write_text(json.dumps(cache_obj), encoding="utf-8")
            os.replace(tmp, path)
        except OSError:
            pass

    def peek_horoscope(self, sign=None):
        chosen = normalize_zodiac_sign(sign or (self.load_settings().get("horoscope") or {}).get("sign"))
        today_key = time.strftime("%Y-%m-%d")
        cache_key = today_key + "|" + chosen
        with self.horoscope_lock:
            cached = self._read_horoscope_cache().get(cache_key)
        if isinstance(cached, dict) and cached.get("horoscope"):
            return dict(cached, signs=ZODIAC_SIGNS)
        if chosen not in self.horoscope_fetching:
            with self.horoscope_lock:
                if cache_key not in self.horoscope_fetching:
                    self.horoscope_fetching.add(cache_key)
                    threading.Thread(target=self._bg_fetch_horoscope, args=(chosen, cache_key), daemon=True).start()
        return dict(build_daily_horoscope_payload(chosen, date_key=today_key), signs=ZODIAC_SIGNS)

    def _bg_fetch_horoscope(self, chosen, cache_key):
        try:
            res = fetch_daily_horoscope(chosen)
            with self.horoscope_lock:
                all_c = self._read_horoscope_cache()
                if len(all_c) >= 24:
                    today_prefix = time.strftime("%Y-%m-%d") + "|"
                    all_c = {k: v for k, v in all_c.items() if k.startswith(today_prefix)}
                all_c[cache_key] = res
                self._write_horoscope_cache(all_c)
        finally:
            with self.horoscope_lock:
                self.horoscope_fetching.discard(cache_key)

    def get_horoscope(self, sign=None, force=False):
        chosen = normalize_zodiac_sign(sign or (self.load_settings().get("horoscope") or {}).get("sign"))
        today_key = time.strftime("%Y-%m-%d")
        cache_key = today_key + "|" + chosen
        if not force:
            with self.horoscope_lock:
                cached = self._read_horoscope_cache().get(cache_key)
            if isinstance(cached, dict) and cached.get("horoscope") and cached.get("source") == "live":
                return dict(cached, signs=ZODIAC_SIGNS)
        res = fetch_daily_horoscope(chosen)
        with self.horoscope_lock:
            all_c = self._read_horoscope_cache()
            if len(all_c) >= 24:
                today_prefix = today_key + "|"
                all_c = {k: v for k, v in all_c.items() if k.startswith(today_prefix)}
            all_c[cache_key] = res
            self._write_horoscope_cache(all_c)
        return dict(res, signs=ZODIAC_SIGNS)

    def read_notes(self):
        mtime = self._mtime_ns(self.notes_file)
        cache_key = ("notes", str(self.notes_file))
        with self._file_cache_lock:
            hit = self._file_cache.get(cache_key)
            if hit and hit[0] == mtime:
                return hit[1]
        with self.notes_lock:
            try:
                data = json.loads(self.notes_file.read_text(encoding="utf-8"))
                val = str(data.get("text", ""))[:2000]
            except (OSError, ValueError, AttributeError):
                val = ""
        with self._file_cache_lock:
            self._file_cache[cache_key] = (mtime, val)
        return val

    def write_notes(self, text):
        with self.notes_lock:
            self.photo_dir.mkdir(parents=True, exist_ok=True)
            tmp = self.photo_dir / ("notes." + secrets.token_hex(6) + ".tmp")
            try:
                tmp.write_text(json.dumps({"text": text[:2000], "at": int(time.time() * 1000)}), encoding="utf-8")
                os.replace(tmp, self.notes_file)
            finally:
                tmp.unlink(missing_ok=True)

    def read_focus(self):
        with self.focus_lock:
            try:
                return json.loads(self.focus_file.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                return None

    def write_focus(self, value):
        with self.focus_lock:
            try:
                current = json.loads(self.focus_file.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                current = None
            if current and current.get("updated", 0) > value["updated"]:
                return current
            self.photo_dir.mkdir(parents=True, exist_ok=True)
            temporary = self.focus_file.with_suffix(".tmp")
            temporary.write_text(json.dumps(value), encoding="utf-8")
            os.replace(temporary, self.focus_file)
            return value

    def read_productivity(self):
        with self.productivity_lock:
            try:
                data = json.loads(self.productivity_file.read_text(encoding="utf-8"))
                todos = data.get("todos") if isinstance(data.get("todos"), list) else []
                reminders = data.get("reminders") if isinstance(data.get("reminders"), list) else []
                return {"todos": todos[:60], "reminders": reminders[:40]}
            except (OSError, ValueError, AttributeError):
                return {"todos": [], "reminders": []}

    def write_productivity(self, payload):
        with self.productivity_lock:
            self.photo_dir.mkdir(parents=True, exist_ok=True)
            todos = [
                {"id": str(t.get("id", ""))[:32], "text": str(t.get("text", ""))[:200], "done": bool(t.get("done"))}
                for t in (payload.get("todos") or [])[:60] if isinstance(t, dict) and str(t.get("text", "")).strip()
            ]
            reminders = [
                {"id": str(r.get("id", ""))[:32], "text": str(r.get("text", ""))[:200], "time": str(r.get("time", ""))[:16]}
                for r in (payload.get("reminders") or [])[:40] if isinstance(r, dict) and str(r.get("text", "")).strip()
            ]
            cleaned = {"todos": todos, "reminders": reminders, "at": int(time.time() * 1000)}
            tmp = self.photo_dir / ("prod." + secrets.token_hex(6) + ".tmp")
            try:
                tmp.write_text(json.dumps(cleaned), encoding="utf-8")
                os.replace(tmp, self.productivity_file)
            finally:
                tmp.unlink(missing_ok=True)
            return cleaned

    def list_album(self):
        if not self.album_dir.is_dir():
            return []
        dir_mtime = self._mtime_ns(self.album_dir)
        cache_key = ("album", str(self.album_dir))
        with self._file_cache_lock:
            hit = self._file_cache.get(cache_key)
            if hit and hit[0] == dir_mtime:
                return list(hit[1])
        files = [p for p in self.album_dir.iterdir() if p.is_file() and re.match(r"^[a-f0-9]{16}\.(jpg|png)$", p.name)]
        files.sort(key=lambda p: p.stat().st_mtime_ns)
        urls = ["/album/" + p.name for p in files]
        with self._file_cache_lock:
            self._file_cache[cache_key] = (dir_mtime, urls)
        return list(urls)

    def sample(self):
        while not self.stop_sampling.is_set():
            now = time.monotonic()
            has_stream = bool(self.native_bridge and self.native_bridge.active_count() > 0)
            active = has_stream or (now - self.last_client_at < 20.0)
            # Release idle desktop renderer if no frames requested for 60s
            if self.last_frame_req and now - self.last_frame_req > 60.0:
                self.last_frame_req = 0.0
                self.release_renderer()
            if active or self.state is None:
                try:
                    state = self.stats.read()
                    with self.state_lock:
                        self.state = state
                except Exception:
                    with self.state_lock:
                        self.state = None
            if not active:
                self.stop_sampling.wait(4.0)
            elif self.client_perf == "eco" and self.client_screen not in ("home", "modular", "stats", "diagnostics"):
                self.stop_sampling.wait(8.0)
            elif self.client_screen in ("home", "modular", "stats", "diagnostics") or self.renderer is not None:
                self.stop_sampling.wait(1.5)
            else:
                self.stop_sampling.wait(4.0)

    def server_close(self):
        self.stop_sampling.set()
        if self.native_bridge:
            self.native_bridge.close()
        if self.renderer:
            self.renderer.close()
        if self.media:
            self.media.close()
        super().server_close()


class Handler(BaseHTTPRequestHandler):
    server_version = "PhoneBoxLite/1.0"
    protocol_version = "HTTP/1.1"

    def setup(self):
        super().setup()
        self.connection.settimeout(15)

    def handle(self):
        try:
            super().handle()
        except OSError:
            pass

    def log_message(self, *_):
        pass

    def reply(self, status, body, content_type="application/json; charset=utf-8", headers=None, cache="no-store"):
        if isinstance(body, (dict, list)):
            body = json.dumps(body, ensure_ascii=True, allow_nan=False).encode("utf-8")
        elif isinstance(body, str):
            body = body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", cache)
        if cache == "no-store":
            self.send_header("Pragma", "no-cache")
            self.send_header("Expires", "0")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Referrer-Policy", "no-referrer")
        for name, value in (headers or {}).items():
            self.send_header(name, value)
        self.end_headers()
        if not getattr(self, "_head_only", False) and body:
            self.wfile.write(body)

    def reply_cached(self, data, content_type, etag, cache="public, max-age=86400"):
        tag = '"' + etag + '"'
        if self.headers.get("If-None-Match") == tag:
            self.send_response(304)
            self.send_header("ETag", tag)
            self.send_header("Cache-Control", cache)
            if cache == "no-store":
                self.send_header("Pragma", "no-cache")
                self.send_header("Expires", "0")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        self.reply(200, data, content_type, headers={"ETag": tag}, cache=cache)

    def valid_request(self):
        try:
            client = ipaddress.ip_address(self.client_address[0])
            host = self.headers.get("Host", "")
            parsed = urlsplit("http://" + host)
            if parsed.hostname not in self.server.allowed_hosts:
                self.server.allowed_hosts.update(local_addresses())
            valid_host = parsed.hostname in self.server.allowed_hosts and (parsed.port or 80) == self.server.server_port
        except ValueError:
            valid_host = False
            client = None
        origin = self.headers.get("Origin")
        if not client or not (client.is_private or client.is_loopback) or not valid_host:
            self.reply(403, {"error": "Use this computer's local dashboard address."})
            return False
        if (origin and origin != "http://" + host) or self.headers.get("Sec-Fetch-Site") == "cross-site":
            self.reply(403, {"error": "Open the dashboard directly."})
            return False
        return True

    def has_key(self):
        return hmac.compare_digest(self.headers.get("X-PhoneBox-Key", "").encode("utf-8"),
                                   self.server.token.encode("utf-8"))

    def screen_cookie(self):
        try:
            cookies = SimpleCookie()
            cookies.load(self.headers.get("Cookie", ""))
            given = cookies["pbl-screen"].value if "pbl-screen" in cookies else ""
            return hmac.compare_digest(given.encode("utf-8"), self.server.token.encode("utf-8"))
        except Exception:
            return False

    def cookie_header(self):
        return {"Set-Cookie": "pbl-screen=" + self.server.token + "; Path=/; HttpOnly; SameSite=Strict"}

    def do_HEAD(self):
        self._head_only = True
        try:
            self._serve_get()
        finally:
            self._head_only = False

    def do_GET(self):
        self._head_only = False
        self._serve_get()

    def _serve_get(self):
        if not self.valid_request():
            return
        path = urlsplit(self.path).path
        if path in ("/wallpaper/background", "/wallpaper/foreground"):
            if not (ipaddress.ip_address(self.client_address[0]).is_loopback or self.screen_cookie() or self.has_key()):
                self.reply(403, {"error": "Pair the display first."})
                return
            picture = self.server.photo_dir / ("photo-" + path.rsplit("/", 1)[1])
            if not picture.is_file():
                self.reply(404, {"error": "No picture uploaded."})
            else:
                data = picture.read_bytes()
                ctype = "image/png" if data.startswith(b"\x89PNG\r\n\x1a\n") else "image/jpeg"
                self.reply_cached(data, ctype, str(picture.stat().st_mtime_ns))
            return
        if path.startswith("/album/"):
            name = path[7:]
            if not re.match(r"^[a-f0-9]{16}\.(jpg|png)$", name):
                self.reply(404, {"error": "Not found"})
                return
            if not (ipaddress.ip_address(self.client_address[0]).is_loopback or self.screen_cookie() or self.has_key()):
                self.reply(401, {"error": "Pair the display first."})
                return
            target = self.server.album_dir / name
            if not target.is_file():
                self.reply(404, {"error": "Not found"})
            else:
                data = target.read_bytes()
                ctype = "image/png" if name.endswith(".png") else "image/jpeg"
                self.reply_cached(data, ctype, name, cache="public, max-age=31536000, immutable")
            return
        if path == "/api/media/art":
            if not (ipaddress.ip_address(self.client_address[0]).is_loopback or self.screen_cookie() or self.has_key()):
                self.reply(401, {"error": "Pair the display first."})
                return
            media = self.server.media.snapshot() if self.server.media else {}
            art = media.get("artwork") or ""
            if isinstance(art, str) and art.startswith("data:image/"):
                head, b64 = art.split(",", 1)
                ctype = "image/png" if "png" in head else "image/jpeg"
                raw = base64.b64decode(b64)
                etag = hashlib.sha256(raw).hexdigest()[:16]
                self.reply_cached(raw, ctype, etag)
                return
            fb = self.server.get_fallback_art_cached(media.get("title", ""), media.get("artist", ""), media.get("album", ""), trigger_fetch=False)
            if fb:
                self.reply_cached(fb[0], fb[1], fb[2])
                return
            self.reply(404, {"error": "No artwork"})
            return
        if path in ("/health", "/setup"):
            if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                self.reply(403, {"error": "Open setup on the computer itself."})
                return
            if path == "/health":
                self.reply(200, {"app": "phonebox-lite", "ready": bool(self.server.renderer and self.server.renderer.snapshot())})
                return
            if time.monotonic() > self.server.pin_expires:
                self.server.pin = "%06d" % secrets.randbelow(1000000)
                self.server.pin_expires = time.monotonic() + 15 * 60
            addresses = local_addresses() or ["127.0.0.1"]
            address = "http://%s:%s/" % (addresses[0], self.server.server_port)
            page = (ROOT / "static" / "setup.html").read_text(encoding="utf-8")
            city = self.server.load_settings().get("city", "")
            page = page.replace("{{ADDRESS}}", html.escape(address)).replace("{{PIN}}", self.server.pin).replace("{{CITY}}", html.escape(city))
            self.reply(200, page, "text/html; charset=utf-8")
            return
        if path == "/screen/frame.jpg":
            if not self.screen_cookie():
                self.reply(401, {"error": "Pair the display first."})
                return
            self.server.touch_client(is_frame=True)
            renderer = self.server.ensure_renderer()
            frame = renderer.snapshot() if renderer else None
            self.reply(200, frame, "image/jpeg") if frame else self.reply(503, {"error": "Desktop display is starting or unavailable."})
            return
        if path == "/api/state":
            if not self.has_key():
                self.reply(401, {"error": "Enter the pairing code shown on your computer."})
                return
            self.server.touch_client()
            with self.server.state_lock:
                state = self.server.state
                if state:
                    state = dict(state, ageMs=max(0, int(time.time() * 1000) - state["at"]))
                    state["media"] = self.server.enrich_media(self.server.media.snapshot() if self.server.media else None, strip_b64=False)
                    state["focus"] = self.server.read_focus()
                    state["displayView"] = self.server.display_view
                    state["note"] = self.server.read_notes()
                    state["productivity"] = self.server.read_productivity()
                    state["photoOptions"] = self.server.photo_options()
                    state["settings"] = self.server.load_settings()
                    state["weather"] = self.server.current_weather()
                    state["album"] = self.server.list_album()
                    state["photo"] = {layer: str(p.stat().st_mtime_ns) if p.is_file() else None
                                      for layer in ("background", "foreground")
                                      for p in [self.server.photo_dir / ("photo-" + layer)]}
            self.reply(200 if state else 503, state or {"error": "Waiting for a PC reading."})
            return
        if path == "/api/lite":
            if not self.has_key():
                self.reply(401, {"error": "Enter the pairing code shown on your computer."})
                return
            self.server.touch_client()
            with self.server.state_lock:
                state = dict(self.server.state) if self.server.state else {"host": socket.gethostname(), "at": int(time.time() * 1000)}
            media = self.server.enrich_media(self.server.media.snapshot() if self.server.media else None, strip_b64=True)
            state["ageMs"] = max(0, int(time.time() * 1000) - state.get("at", int(time.time() * 1000)))
            state["media"] = media
            state["weather"] = self.server.current_weather()
            state["horoscope"] = self.server.peek_horoscope()
            state["album"] = self.server.list_album()
            state["note"] = self.server.read_notes()
            state["productivity"] = self.server.read_productivity()
            state["focus"] = self.server.read_focus()
            state["displayView"] = self.server.display_view
            state["photoOptions"] = self.server.photo_options()
            state["settings"] = self.server.load_settings()
            state["uiVersion"] = self.server.ui_version()
            state["photo"] = {layer: str(p.stat().st_mtime_ns) if p.is_file() else None
                              for layer in ("background", "foreground")
                              for p in [self.server.photo_dir / ("photo-" + layer)]}
            self.reply(200, state)
            return
        if path == "/api/wallpapers":
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            self.reply(200, {"items": WALLPAPER_CATALOG, "album": self.server.list_album()})
            return
        if path == "/api/settings":
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            self.reply(200, self.server.load_settings())
            return
        if path == "/api/productivity":
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            self.reply(200, self.server.read_productivity())
            return
        if path == "/api/migrate/export":
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            photo_meta = {
                layer: str(p.stat().st_mtime_ns) if p.is_file() else None
                for layer in ("background", "foreground")
                for p in [self.server.photo_dir / ("photo-" + layer)]
            }
            self.reply(200, {
                "version": 2,
                "host": socket.gethostname(),
                "port": self.server.server_port,
                "streamPort": self.server.native_bridge.stream_port if self.server.native_bridge else None,
                "settings": self.server.load_settings(),
                "note": self.server.read_notes(),
                "productivity": self.server.read_productivity(),
                "focus": self.server.read_focus(),
                "photoOptions": self.server.photo_options(),
                "photo": photo_meta,
                "wallpapers": WALLPAPER_CATALOG,
                "album": self.server.list_album(),
                "weather": self.server.current_weather(),
            })
            return
        if path == "/api/diagnostics":
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            with self.server.state_lock:
                st = dict(self.server.state) if self.server.state else {}
            self.reply(200, {
                "host": socket.gethostname(),
                "port": self.server.server_port,
                "streamPort": self.server.native_bridge.stream_port if self.server.native_bridge else None,
                "streamClients": self.server.native_bridge.active_count() if self.server.native_bridge else 0,
                "desktopRendererActive": bool(self.server.renderer and self.server.renderer.snapshot()),
                "mediaWorkerActive": bool(self.server.media and self.server.media.process and self.server.media.process.poll() is None),
                "clientScreen": self.server.client_screen,
                "clientPerf": self.server.client_perf,
                "cpu": st.get("cpu"),
                "memory": st.get("memory"),
                "uptimeSec": st.get("uptimeSec"),
            })
            return
        if path.startswith("/wallpapers/"):
            name = path[12:]
            if not re.match(r"^[a-z0-9-]+\.(jpg|png)$", name):
                self.reply(404, {"error": "Not found"})
                return
            if not (ipaddress.ip_address(self.client_address[0]).is_loopback or self.screen_cookie() or self.has_key()):
                self.reply(401, {"error": "Pair the display first."})
                return
            target = ROOT / "static" / "wallpapers" / name
            if not target.is_file():
                self.reply(404, {"error": "Not found"})
            else:
                data = target.read_bytes()
                ctype = "image/png" if name.endswith(".png") else "image/jpeg"
                self.reply_cached(data, ctype, hashlib.sha256(data).hexdigest()[:16])
            return
        if path == "/manifest.webmanifest":
            manifest = {
                "name": "PhoneBox Display", "short_name": "PhoneBox",
                "start_url": "/", "scope": "/", "display": "fullscreen",
                "orientation": "landscape", "background_color": "#101217", "theme_color": "#101217",
                "icons": [{"src": "/default-photo.svg", "sizes": "any", "type": "image/svg+xml", "purpose": "any"}]
            }
            self.reply(200, manifest, content_type="application/manifest+json; charset=utf-8")
            return
        if path == "/api/local/photo-options":
            if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                self.reply(403, {"error": "Manage photos on your computer."})
                return
            self.reply(200, self.server.photo_options())
            return
        if path == "/api/focus":
            if not self.has_key():
                self.reply(401, {"error": "Pair the display first."})
                return
            self.reply(200, {"focus": self.server.read_focus()})
            return
        if path == "/api/notes":
            if not self.has_key():
                self.reply(401, {"error": "Enter the pairing code shown on your computer."})
                return
            self.reply(200, {"text": self.server.read_notes()})
            return
        if path == "/api/album":
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            self.reply(200, {"items": self.server.list_album()})
            return
        if path == "/api/lyrics":
            if not self.has_key():
                self.reply(401, {"error": "Enter the pairing code shown on your computer."})
                return
            media = self.server.media.snapshot() if self.server.media else {}
            if not media.get("available"):
                self.reply(200, {"available": False, "synced": [], "plain": "", "key": ""})
                return
            self.reply(200, self.server.get_lyrics_cached(
                media.get("title", ""), media.get("artist", ""),
                album=media.get("album", ""), duration=media.get("duration")
            ))
            return
        if path == "/api/horoscope":
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            qs = urlsplit(self.path).query
            sign_param = None
            force_refresh = False
            for part in qs.split("&"):
                if part.startswith("sign="):
                    sign_param = part[5:]
                elif part == "refresh=1":
                    force_refresh = True
            self.reply(200, self.server.get_horoscope(sign_param, force=force_refresh))
            return
        apk_routes = ("/download/phonebox.apk", "/download", "/download/", "/apk", "/apk/", "/phonebox.apk")
        if path == "/api/app/version":
            apk_path = ROOT.parent / "phonebox-android" / "dist" / "PhoneBox.apk"
            size = apk_path.stat().st_size if apk_path.is_file() else 0
            self.reply(200, {"version": "2.7.2", "versionCode": 30, "available": apk_path.is_file(), "apkSize": size, "apkUrl": "/download/PhoneBox.apk"})
            return
        if path.lower() in apk_routes:
            apk_path = ROOT.parent / "phonebox-android" / "dist" / "PhoneBox.apk"
            if not apk_path.is_file():
                self.reply(404, {"error": "PhoneBox.apk has not been built yet."})
                return
            data = apk_path.read_bytes()
            total = len(data)
            rng = self.headers.get("Range", "")
            start, end, status = 0, total - 1, 200
            if rng.startswith("bytes="):
                try:
                    spec = rng[6:].split(",")[0].strip()
                    p0, p1 = spec.split("-", 1)
                    if p0 == "" and p1:
                        cnt = int(p1)
                        start = max(0, total - cnt)
                    elif p0:
                        start = int(p0)
                        end = int(p1) if p1 else total - 1
                    if 0 <= start <= end < total:
                        status = 206
                    else:
                        self.send_response(416)
                        self.send_header("Content-Range", "bytes */%d" % total)
                        self.end_headers()
                        return
                except ValueError:
                    start, end, status = 0, total - 1, 200
            chunk = data[start:end + 1] if status == 206 else data
            self.send_response(status)
            self.send_header("Content-Type", "application/vnd.android.package-archive")
            self.send_header("Content-Disposition", 'attachment; filename="PhoneBox.apk"')
            self.send_header("Accept-Ranges", "bytes")
            if status == 206:
                self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, total))
            self.send_header("Content-Length", str(len(chunk)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            if not getattr(self, "_head_only", False) and chunk:
                self.wfile.write(chunk)
            return
        files = {"/": ("viewer.html", "text/html; charset=utf-8"),
                 "/viewer.js": ("viewer.js", "text/javascript; charset=utf-8"),
                 "/desktop/": ("homeview.html", "text/html; charset=utf-8"),
                 "/homeview.css": ("homeview.css", "text/css; charset=utf-8"),
                 "/homeview.js": ("homeview.js", "text/javascript; charset=utf-8"),
                 "/default-photo.svg": ("default-photo.svg", "image/svg+xml"),
                 "/presets/photo-warm.jpg": ("presets/photo-warm.jpg", "image/jpeg"),
                 "/presets/city-night.jpg": ("presets/city-night.jpg", "image/jpeg"),
                 "/presets/sky-clouds.jpg": ("presets/sky-clouds.jpg", "image/jpeg"),
                 "/presets/liquid-bg.jpg": ("presets/liquid-bg.jpg", "image/jpeg")}
        desktop_only = ("/desktop/", "/homeview.css", "/homeview.js")
        if path in desktop_only and not ipaddress.ip_address(self.client_address[0]).is_loopback:
            self.reply(403, {"error": "Dashboard rendering runs on the desktop only."})
            return
        if path in ("/default-photo.svg", "/presets/photo-warm.jpg", "/presets/city-night.jpg", "/presets/sky-clouds.jpg", "/presets/liquid-bg.jpg"):
            if not (ipaddress.ip_address(self.client_address[0]).is_loopback or self.screen_cookie() or self.has_key()):
                self.reply(403, {"error": "Pair the display first."})
                return
            name, content_type = files[path]
            data = (ROOT / "static" / name).read_bytes()
            self.reply_cached(data, content_type, hashlib.sha256(data).hexdigest()[:16])
            return
        if path not in files:
            self.reply(404, {"error": "Not found"})
            return
        name, content_type = files[path]
        raw = (ROOT / "static" / name).read_bytes()
        if path == "/":
            raw = raw.replace(b"__PBL_UI_VER__", self.server.ui_version().encode("ascii"))
        if path in ("/", "/viewer.js"):
            print(f"[TABLET] {self.client_address[0]} GET {self.path} ver={self.server.ui_version()} ua={self.headers.get('User-Agent', '')[:120]}", flush=True)
        self.reply(200, raw, content_type)

    def do_POST(self):
        if not self.valid_request():
            return
        if self.path in ("/api/local/photo/background", "/api/local/photo/foreground"):
            self.upload_photo()
            return
        if self.path in ("/api/local/photo/clear-background", "/api/local/photo/clear-foreground"):
            if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                self.reply(403, {"error": "Manage photos on your computer."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if length < 0 or length > 128:
                    raise ValueError()
                self.rfile.read(length)
                if self.path.endswith("clear-background"):
                    (self.server.photo_dir / "photo-background").unlink(missing_ok=True)
                (self.server.photo_dir / "photo-foreground").unlink(missing_ok=True)
                self.reply(200, {"ok": True})
            except (ValueError, OSError):
                self.reply(400, {"error": "Could not clear photo."})
            return
        if self.path == "/api/local/album":
            self.upload_album_photo()
            return
        if self.path == "/api/local/album/clear":
            if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                self.reply(403, {"error": "Manage photos on the computer itself."})
                return
            if self.server.album_dir.is_dir():
                for item in self.server.album_dir.iterdir():
                    if item.is_file():
                        item.unlink(missing_ok=True)
            self.reply(200, {"ok": True, "items": []})
            return
        if self.path == "/api/local/settings":
            if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                self.reply(403, {"error": "Change settings on the computer itself."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 1024:
                    raise ValueError()
                data = json.loads(self.rfile.read(length))
                city = str(data.get("city", "")).strip()[:80]
                self.server.save_settings({"city": city})
                self.server.refresh_weather(force=True)
                self.reply(200, {"ok": True})
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid settings."})
            return
        if self.path == "/api/view":
            if not self.has_key():
                self.reply(401, {"error": "Pair the display first."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 256:
                    raise ValueError()
                data = json.loads(self.rfile.read(length))
                view = data.get("view")
                if view not in ("home", "apps", "clock", "photos", "music", "horoscope", "robot", "focus", "notes", "weather", "settings"):
                    raise ValueError()
                with self.server.view_lock:
                    self.server.display_view = view
                self.reply(200, {"ok": True})
            except (ValueError, OSError, AttributeError, UnicodeError):
                self.reply(400, {"error": "Invalid display view."})
            return
        if self.path == "/api/local/photo-options":
            if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                self.reply(403, {"error": "Manage photos on your computer."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 1024:
                    raise ValueError()
                data = json.loads(self.rfile.read(length))
                if data.get("mode") not in ("auto", "single", "slideshow") or data.get("clock") not in ("top", "center", "bottom", "off"):
                    raise ValueError()
                for k, low, high in (("interval", 5, 3600), ("x", 0, 100), ("y", 0, 100), ("shade", 0, 70)):
                    if type(data.get(k)) is not int or not low <= data[k] <= high:
                        raise ValueError()
                self.server.save_settings({"photo": {k: data[k] for k in ("mode", "clock", "interval", "x", "y", "shade")}})
                self.reply(200, {"ok": True})
            except (ValueError, OSError, AttributeError, UnicodeError):
                self.reply(400, {"error": "Invalid photo options."})
            return
        if self.path == "/api/focus":
            if not self.has_key():
                self.reply(401, {"error": "Pair the display first."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 1024:
                    raise ValueError()
                value = json.loads(self.rfile.read(length))
                keys = ("duration", "left", "end", "updated")
                if not isinstance(value, dict) or any(type(value.get(k)) is not int for k in keys):
                    raise ValueError()
                if not (0 < value["duration"] <= 86400 and 0 <= value["left"] <= value["duration"] and
                        0 <= value["end"] <= 4102444800000 and 0 <= value["updated"] <= 4102444800000):
                    raise ValueError()
                self.reply(200, {"focus": self.server.write_focus({k: value[k] for k in keys})})
            except (ValueError, OSError, UnicodeError):
                self.reply(400, {"error": "Could not save timer."})
            return
        if self.path == "/api/notes":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 8192:
                    raise ValueError()
                raw = self.rfile.read(length)
                data = json.loads(raw)
                if not isinstance(data, dict) or not isinstance(data.get("text"), str):
                    raise ValueError()
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid note."})
                return
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            self.server.write_notes(data["text"])
            self.reply(200, {"ok": True})
            return
        if self.path == "/api/settings":
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 16384:
                    raise ValueError()
                data = json.loads(self.rfile.read(length))
                if not isinstance(data, dict):
                    raise ValueError()
                # Prevent remote tablet from modifying desktop-only city/customShortcuts
                if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                    data.pop("customShortcuts", None)
                saved = self.server.save_settings(data)
                self.reply(200, saved)
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid settings."})
            return
        if self.path == "/api/settings/reset":
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            self.reply(200, self.server.reset_appearance_settings())
            return
        if self.path == "/api/horoscope":
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 256:
                    raise ValueError()
                data = json.loads(self.rfile.read(length))
                raw_sign = re.sub(r"[^a-z]", "", str(data.get("sign", "")).lower()) if isinstance(data, dict) else ""
                if raw_sign not in ZODIAC_MAP:
                    raise ValueError()
                self.server.save_settings({"horoscope": {"sign": raw_sign}})
                self.reply(200, self.server.get_horoscope(raw_sign))
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid zodiac sign."})
            return
        if self.path == "/api/local/shortcuts":
            if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                self.reply(403, {"error": "Manage custom websites on the computer itself."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 4096:
                    raise ValueError()
                data = json.loads(self.rfile.read(length))
                raw_urls = data.get("customShortcuts") if isinstance(data, dict) else None
                if not isinstance(raw_urls, dict):
                    raise ValueError()
                clean = {}
                for k, v in list(raw_urls.items())[:12]:
                    kid = re.sub(r"[^a-z0-9_-]", "", str(k).lower())[:24]
                    url = str(v).strip()
                    if kid and (url.startswith("https://") or url.startswith("http://")) and len(url) <= 240:
                        clean[kid] = url
                self.server.save_settings({"customShortcuts": clean})
                self.reply(200, {"ok": True, "customShortcuts": clean})
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid custom shortcuts."})
            return
        if self.path == "/api/productivity":
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 16384:
                    raise ValueError()
                data = json.loads(self.rfile.read(length))
                if not isinstance(data, dict):
                    raise ValueError()
                saved = self.server.write_productivity(data)
                self.reply(200, saved)
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid productivity data."})
            return
        if self.path == "/api/client-log":
            if not (self.has_key() or ipaddress.ip_address(self.client_address[0]).is_loopback):
                self.reply(401, {"error": "Pair the display first."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if 0 < length <= 2048:
                    info = json.loads(self.rfile.read(length))
                    print(f"[TABLET-LOG] {self.client_address[0]} {info}", flush=True)
            except (ValueError, UnicodeError, OSError):
                pass
            self.reply(200, {"ok": True})
            return
        if self.path == "/screen/mode":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 256:
                    raise ValueError()
                data = json.loads(self.rfile.read(length))
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid mode."})
                return
            if not self.has_key():
                self.reply(401, {"error": "Pair the display first."})
                return
            mode = data.get("mode") if isinstance(data, dict) else None
            if mode not in ("tablet", "desktop", "native"):
                self.reply(400, {"error": "Unknown mode."})
                return
            if mode in ("tablet", "native"):
                self.server.release_renderer()
            else:
                self.server.ensure_renderer()
            self.reply(200, {"ok": True, "mode": mode})
            return
        if self.path == "/api/local/usb-connect":
            if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                self.reply(403, {"error": "Initiate USB bridge from this computer."})
                return
            if not self.server.native_bridge:
                self.reply(503, {"ok": False, "error": "Native bridge inactive."})
                return
            ok, msg = self.server.native_bridge.connect_usb_once("127.0.0.1", 8783)
            if ok:
                self.server.native_bridge.ensure_usb_watch("127.0.0.1", 8783)
            self.reply(200 if ok else 503, {"ok": ok, "message": msg})
            return
        if self.path == "/api/local/stop":
            if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                self.reply(403, {"error": "Stop the companion on the computer itself."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 128:
                    raise ValueError()
                self.rfile.read(length)
                if self.headers.get("Content-Type", "").split(";")[0] != "application/json":
                    raise ValueError()
            except (ValueError, OSError):
                self.reply(400, {"error": "Invalid request."})
                return
            self.reply(200, {"ok": True})
            threading.Thread(target=self.server.shutdown, daemon=True).start()
            return
        if self.path in ("/screen/session", "/screen/input", "/api/control"):
            self.desktop_action()
            return
        if self.path != "/api/pair":
            self.reply(404, {"error": "Not found"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 128:
                raise ValueError()
            # Consume the bounded body before replying. Closing a Windows socket with
            # unread request bytes can reset it and discard the error response.
            raw = self.rfile.read(length)
        except (ValueError, OSError):
            self.reply(400, {"error": "Enter the six-digit code from your computer."})
            return
        now = time.monotonic()
        with self.server.pair_lock:
            # Bounded, per-address attempts; unsuccessful callers cannot lock out other tablets.
            self.server.pair_attempts = {k: v for k, v in self.server.pair_attempts.items() if now - v[0] < 60}
            address = self.client_address[0]
            first, count = self.server.pair_attempts.get(address, (now, 0))
            if count >= 8:
                self.reply(429, {"error": "Too many attempts. Wait a minute and try again."})
                return
            if len(self.server.pair_attempts) >= 256 and address not in self.server.pair_attempts:
                self.reply(429, {"error": "Please try again in a minute."})
                return
            self.server.pair_attempts[address] = (first, count + 1)
        try:
            if self.headers.get("Content-Type", "").split(";")[0] != "application/json":
                raise ValueError()
            data = json.loads(raw)
            code = data.get("code") if isinstance(data, dict) else None
            if not isinstance(code, str) or len(code) != 6:
                raise ValueError()
        except (ValueError, UnicodeError, OSError):
            self.reply(400, {"error": "Enter the six-digit code from your computer."})
            return
        if now > self.server.pin_expires:
            self.reply(410, {"error": "Code expired. Restart the companion on your computer for a new code."})
        elif hmac.compare_digest(code.encode("utf-8"), self.server.pin.encode("utf-8")):
            self.reply(200, {"key": self.server.token}, headers=self.cookie_header())
        else:
            self.reply(403, {"error": "That code does not match. Check the computer and try again."})

    def upload_photo(self):
        if not ipaddress.ip_address(self.client_address[0]).is_loopback:
            self.reply(403, {"error": "Choose pictures on the computer itself."})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 8 * 1024 * 1024:
                raise ValueError()
            data = self.rfile.read(length)
            layer = self.path.rsplit("/", 1)[1]
            png = data.startswith(b"\x89PNG\r\n\x1a\n")
            jpeg = data.startswith(b"\xff\xd8\xff")
            if not (png or jpeg) or (layer == "foreground" and not png):
                raise ValueError()
            self.server.photo_dir.mkdir(parents=True, exist_ok=True)
            destination = self.server.photo_dir / ("photo-" + layer)
            temporary = self.server.photo_dir / ("photo-" + layer + "." + secrets.token_hex(8) + ".tmp")
            try:
                temporary.write_bytes(data)
                os.replace(temporary, destination)
            finally:
                temporary.unlink(missing_ok=True)
            # A cutout belongs to its original background. Don't keep a mismatched subject.
            if layer == "background":
                (self.server.photo_dir / "photo-foreground").unlink(missing_ok=True)
            self.reply(200, {"ok": True})
        except (ValueError, OSError):
            self.reply(400, {"error": "Choose a JPEG or PNG under 8 MB. A foreground layer must be a transparent PNG."})

    def upload_album_photo(self):
        if not ipaddress.ip_address(self.client_address[0]).is_loopback:
            self.reply(403, {"error": "Choose pictures on the computer itself."})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 12 * 1024 * 1024:
                raise ValueError()
            data = self.rfile.read(length)
            png = data.startswith(b"\x89PNG\r\n\x1a\n")
            jpeg = data.startswith(b"\xff\xd8\xff")
            if not (png or jpeg):
                raise ValueError()
            if len(self.server.list_album()) >= 200:
                self.reply(400, {"error": "Album limit reached (200 photos)."})
                return
            self.server.album_dir.mkdir(parents=True, exist_ok=True)
            digest = hashlib.sha256(data).hexdigest()[:16]
            ext = ".png" if png else ".jpg"
            dest = self.server.album_dir / (digest + ext)
            tmp = self.server.album_dir / (digest + "." + secrets.token_hex(6) + ".tmp")
            try:
                tmp.write_bytes(data)
                os.replace(tmp, dest)
            finally:
                tmp.unlink(missing_ok=True)
            self.reply(200, {"ok": True, "items": self.server.list_album()})
        except (ValueError, OSError):
            self.reply(400, {"error": "Choose a JPEG or PNG under 12 MB."})

    def desktop_action(self):
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 16384:
                raise ValueError()
            raw = self.rfile.read(length)
            if self.headers.get("Content-Type", "").split(";")[0] != "application/json":
                raise ValueError()
            data = json.loads(raw)
            if not isinstance(data, dict):
                raise ValueError()
        except (ValueError, UnicodeError, OSError):
            self.reply(400, {"error": "Invalid request."})
            return
        if not self.has_key():
            self.reply(401, {"error": "Pair the display first."})
            return
        if self.path == "/screen/session":
            is_tablet = isinstance(data, dict) and data.get("mode") == "tablet"
            renderer = None if is_tablet else self.server.ensure_renderer()
            self.server.touch_client(is_frame=not is_tablet)
            self.reply(200, {"ready": bool(renderer and renderer.snapshot()),
                             "width": getattr(renderer, "width", 1024),
                             "height": getattr(renderer, "height", 600)}, headers=self.cookie_header())
            return
        if self.path == "/screen/input":
            kind = data.get("type")
            valid = False
            if kind == "tap":
                valid = all(type(data.get(axis)) in (int, float) and 0 <= data[axis] < limit
                            for axis, limit in (("x", getattr(self.server.renderer, "width", 1024)),
                                                ("y", getattr(self.server.renderer, "height", 600))))
                data = {"type": kind, "x": data.get("x"), "y": data.get("y")}
            elif kind == "viewport":
                valid = (type(data.get("width")) is int and 240 <= data["width"] <= 2048
                         and type(data.get("height")) is int and 160 <= data["height"] <= 1200)
                data = {"type": kind, "width": data.get("width"), "height": data.get("height")}
            elif kind == "swipe":
                valid = data.get("direction") in ("left", "right", "up", "down")
                data = {"type": kind, "direction": data.get("direction")}
            elif kind == "scroll":
                valid = type(data.get("delta")) is int and -1800 <= data["delta"] <= 1800
                data = {"type": kind, "delta": data.get("delta")}
            elif kind == "text":
                valid = isinstance(data.get("text"), str) and len(data["text"]) <= 2000
                data = {"type": kind, "text": data.get("text")}
            elif kind == "key":
                valid = data.get("key") in ("Enter", "Backspace", "Escape", "Tab")
                data = {"type": kind, "key": data.get("key")}
            if not valid:
                self.reply(400, {"error": "Invalid display input."})
            elif not self.server.renderer or not self.server.renderer.send_and_wait(data):
                self.reply(503, {"error": "Desktop display is unavailable."})
            else:
                self.reply(200, {"ok": True})
            return
        if data.get("kind") == "media" and data.get("action") in ("toggle", "next", "previous", "shuffle", "repeat", "seek"):
            if not self.server.media:
                self.reply(200, {"ok": False, "error": "Windows media is unavailable."})
                return
            if data["action"] == "seek":
                pos = data.get("position")
                if type(pos) not in (int, float) or pos < 0 or pos > 86400:
                    self.reply(400, {"error": "Invalid seek position."})
                    return
                self.reply(200, self.server.media.call("seek", position=float(pos)))
            else:
                self.reply(200, self.server.media.call(data["action"]))
        elif data.get("kind") == "volume" and data.get("action") in ("up", "down", "mute"):
            self.reply(200, self.server.media.call("vol_" + data["action"]) if self.server.media else
                       {"ok": False, "error": "Windows audio is unavailable."})
        elif data.get("kind") == "shortcut":
            sc_id = data.get("id")
            custom_urls = self.server.load_settings().get("customShortcuts") or {}
            allowed = (
                "calculator", "notepad", "files", "browser", "chatgpt", "antigravity",
                "gemini", "claude", "youtube", "elivate", "applemusic", "spotify",
                "calendar", "github", "windows_settings", "screenshot",
                "show_desktop", "task_view", "lock_screen", "mic_mute", "media_mute",
            )
            if sc_id not in allowed and sc_id not in custom_urls:
                self.reply(400, {"error": "Unknown control."})
                return
            try:
                from media import launch_shortcut
                launch_shortcut(sc_id, custom_urls=custom_urls)
                self.reply(200, {"ok": True})
            except (OSError, ValueError):
                self.reply(200, {"ok": False, "error": "Windows could not open that app."})
        else:
            self.reply(400, {"error": "Unknown control."})


def _stop_prior_local_server(port):
    if port <= 0:
        return
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=0.25):
            pass
    except OSError:
        return
    try:
        req = Request(
            "http://127.0.0.1:%d/api/local/stop" % port,
            data=b"{}",
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        with urlopen(req, timeout=1.5):
            pass
    except Exception:
        return
    deadline = time.monotonic() + 2.5
    while time.monotonic() < deadline:
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=0.3):
                pass
            time.sleep(0.15)
        except OSError:
            break


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8780)
    parser.add_argument("--bind", default="0.0.0.0")
    parser.add_argument("--no-render", action="store_true", help="Serve APIs only, without the desktop display")
    parser.add_argument("--open-setup", action="store_true", help="Open the computer's pairing page")
    args = parser.parse_args()
    config = ROOT / ".local" / "connection.json"
    config.parent.mkdir(exist_ok=True)
    pid_file = ROOT / ".local" / ("server_%d.pid" % args.port)
    _stop_prior_local_server(args.port)
    try:
        token = json.loads(config.read_text(encoding="utf-8"))["key"]
        if not isinstance(token, str) or len(token) != 64:
            raise ValueError()
    except (OSError, ValueError, KeyError, TypeError):
        token = secrets.token_hex(32)
        config.write_text(json.dumps({"key": token}), encoding="utf-8")
    try:
        factory = None
        if not args.no_render:
            from renderer import DesktopRenderer
            from media import Media
            factory = lambda: DesktopRenderer(server.server_port, token)
        server = DashboardServer((args.bind, args.port), token, WindowsStats(), renderer_factory=factory)
        if not args.no_render:
            server.media = Media()
        try:
            from native_bridge import NativeBridge
            server.native_bridge = NativeBridge(server, bind=args.bind, stream_port=args.port + 1, local_addrs_fn=local_addresses)
        except OSError:
            server.native_bridge = None
    except (OSError, RuntimeError) as error:
        parser.exit(1, "Could not start PhoneBox Lite: %s\n" % error)
    try:
        pid_file.write_text(str(os.getpid()), encoding="utf-8")
    except OSError:
        pass
    print("\n  PHONEBOX LITE\n  Keep this window open while using the tablet.\n", flush=True)
    addresses = local_addresses() if args.bind == "0.0.0.0" else [args.bind]
    for address in addresses:
        print("  Open on tablet: http://%s:%s/" % (address, server.server_port), flush=True)
    if server.native_bridge:
        print("  Native TCP/UDP stream port: %s" % server.native_bridge.stream_port, flush=True)
    print("  Computer preview: http://127.0.0.1:%s/" % server.server_port, flush=True)
    print("\n  Pairing code: %s (valid for 15 minutes)" % server.pin, flush=True)
    print("  Both devices must use the same home Wi-Fi. Ctrl+C stops the companion.\n", flush=True)
    if args.open_setup:
        import webbrowser
        threading.Timer(0.6, lambda: webbrowser.open("http://127.0.0.1:%s/setup" % server.server_port)).start()
    try:
        server.serve_forever(poll_interval=0.5)
    except KeyboardInterrupt:
        pass
    finally:
        try:
            pid_file.unlink(missing_ok=True)
        except OSError:
            pass
        server.server_close()


if __name__ == "__main__":
    main()
