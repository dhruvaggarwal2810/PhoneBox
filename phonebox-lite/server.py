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
from urllib.parse import parse_qs, quote, unquote, urlencode, urlsplit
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


APPLE_CACHE_VER = 2

DEFAULT_FAVORITE_ARTISTS = [
    "The Weeknd", "Cheema Y & Gur Sidhu", "Drake", "Don Toliver", "Lithe",
    "Travis Scott", "The Neighbourhood", "Charlie Puth", "Rihanna",
    "Wiz Khalifa", "Taylor Swift", "Arijit Singh",
]

FAVORITE_ARTIST_PINS = {
    "the weeknd": ["1440870373", "1499385848", "1793702595", "1682817924"],
    "cheema y & gur sidhu": ["6838298907", "1796165811"],
    "drake": ["1475179452"],
    "don toliver": ["1502318851"],
    "lithe": ["1802998921", "1849033111"],
    "travis scott": ["1708274558"],
    "the neighbourhood": ["1030115907"],
}

ARTIST_ACCENT_PRESETS = [
    ("#C22539", "#D4891C"),
    ("#1E3A8A", "#7C3AED"),
    ("#BE123C", "#F43F5E"),
    ("#B45309", "#15803D"),
    ("#6D28D9", "#EC4899"),
    ("#0F766E", "#0284C7"),
]


def _mzstatic_art_url(raw_url, size=512):
    u = str(raw_url or "").strip()
    if not u:
        return ""
    u = re.sub(r"/\d+x\d+bb\.(jpg|jpeg|png)$", "/%dx%dbb.\\1" % (size, size), u)
    return u


def _wrap_apple_art_path(raw_url):
    u = _mzstatic_art_url(raw_url, 512)
    if not re.match(r"^https://is\d*-ssl\.mzstatic\.com/[^\s<>\"']+\.(jpg|jpeg|png)$", u, re.I):
        return ""
    return "/api/apple/art?u=" + quote(u, safe="")


def _valid_apple_music_url(raw_url):
    raw = str(raw_url or "").strip()
    if not raw or len(raw) > 300 or any(c.isspace() or c in ('"', "'", "<", ">") for c in raw):
        return False
    parts = urlsplit(raw)
    return parts.scheme.lower() in ("https", "musics") and parts.netloc.lower() in ("music.apple.com", "embed.music.apple.com")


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
        "favoriteArtists": list(DEFAULT_FAVORITE_ARTISTS),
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
        self.hosts_lock = threading.Lock()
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
        self.apple_lock = threading.Lock()
        self.apple_art_cache = {}
        self.apple_mem_cache = None
        self.apple_mem_cache_path = None
        self._file_cache = {}
        self._file_cache_lock = threading.Lock()
        self.photo_dir = ROOT / ".local"
        self.apple_cache_file = self.photo_dir / "apple_music_cache.json"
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
        self.doc_lock = threading.Lock()
        self.device_lock = threading.Lock()
        self.leases_lock = threading.Lock()
        self.nonce_lock = threading.Lock()
        self._doc_cache = None
        self._doc_cache_sig = None
        self._devices_cache = None
        self._devices_cache_path = None
        self._master_cred_gen = 1
        self._last_seen_persist_at = {}
        self.connection_file = ROOT / ".local" / "connection.json"
        self.focus_file = self.photo_dir / "focus.json"
        self.view_lock = threading.Lock()
        self.display_view = None
        self.last_client_at = 0.0
        self.last_frame_req = 0.0
        self.client_screen = "clock"
        self.client_perf = "balanced"
        self.http_leases = {}
        self._prev_media_wanted = False
        self.recent_nonces = {}
        self.native_bridge = None
        self.wallpaper_dir = ROOT / "static" / "wallpapers"
        self.wallpaper_catalog = WALLPAPER_CATALOG
        self.state = None
        self.state_lock = threading.Lock()
        self.change_lock = threading.Lock()
        self.change_seq = 0
        self.stop_sampling = threading.Event()
        if stats:
            self.sampler = threading.Thread(target=self.sample, daemon=True)
            self.sampler.start()
            self.refresh_weather()

    def pairing_allowed(self, address, now=None):
        """Use one bounded attempt format across HTTP and native pairing."""
        now = time.monotonic() if now is None else now
        with self.pair_lock:
            stale_ips = [ip for ip, ts in self.pair_attempts.items() if not any(now - t < 60.0 for t in ts)]
            for ip in stale_ips:
                self.pair_attempts.pop(ip, None)
            is_known = address in self.pair_attempts
            recent = [t for t in self.pair_attempts.get(address, []) if now - t < 60.0]
            if is_known:
                self.pair_attempts[address] = recent
            return len(recent) < 8 and (is_known or len(self.pair_attempts) < 256)

    def pairing_failed(self, address, now=None):
        now = time.monotonic() if now is None else now
        with self.pair_lock:
            recent = [t for t in self.pair_attempts.get(address, []) if now - t < 60.0]
            recent.append(now)
            self.pair_attempts[address] = recent[-8:]

    def pairing_succeeded(self, address):
        with self.pair_lock:
            self.pair_attempts.pop(address, None)

    def bump_change(self):
        with self.change_lock:
            self.change_seq += 1
            return self.change_seq

    def get_change_seq(self):
        with self.change_lock:
            return self.change_seq

    def touch_client(self, is_frame=False, screen=None, perf=None, client_id=None):
        now = time.monotonic()
        self.last_client_at = now
        if screen:
            self.client_screen = screen
        if perf:
            self.client_perf = perf
        if is_frame:
            self.last_frame_req = now
        lease_key = client_id or ("frame" if is_frame else "http")
        with self.leases_lock:
            if len(self.http_leases) >= 64:
                self.http_leases = {k: v for k, v in self.http_leases.items() if now - v["at"] < 20.0}
            prev = self.http_leases.get(lease_key) or {}
            self.http_leases[lease_key] = {
                "screen": screen or prev.get("screen") or self.client_screen,
                "perf": perf or prev.get("perf") or self.client_perf,
                "at": now,
            }

    def release_client_lease(self, client_id):
        if not client_id:
            return
        with self.leases_lock:
            self.http_leases.pop(client_id, None)
        self.reconcile_media_demand()

    def effective_demand(self):
        now = time.monotonic()
        leases = []
        if self.native_bridge and hasattr(self.native_bridge, "snapshot_clients"):
            leases.extend(self.native_bridge.snapshot_clients())
        with self.leases_lock:
            expired = [k for k, v in self.http_leases.items() if now - v["at"] >= 20.0]
            for k in expired:
                self.http_leases.pop(k, None)
            leases.extend(list(self.http_leases.values()))
        active = bool(leases) or (now - self.last_client_at < 20.0)
        if not active:
            return {"active": False, "interval": 5.0, "media_wanted": False}
        fast_screens = ("home", "home_quiet", "modular", "stats", "diagnostics")
        media_screens = ("music", "artists", "home", "modular", "robot", "apps")
        has_fast = self.renderer is not None or any(l.get("screen") in fast_screens for l in leases)
        all_eco_or_idle = bool(leases) and all(l.get("perf") == "eco" or l.get("screen") == "idle" for l in leases)
        media_wanted = any(l.get("screen") in media_screens for l in leases)
        if has_fast:
            interval = 1.5
        elif all_eco_or_idle:
            interval = 8.0
        else:
            interval = 4.0
        return {"active": True, "interval": interval, "media_wanted": media_wanted}

    def reconcile_media_demand(self, demand=None):
        """Suspend active media helper once no connected client wants media."""
        if demand is None:
            demand = self.effective_demand()
        wanted = bool(demand.get("media_wanted"))
        with self.leases_lock:
            prev = self._prev_media_wanted
            self._prev_media_wanted = wanted
        if prev and not wanted and self.media and hasattr(self.media, "suspend_if_idle"):
            self.media.suspend_if_idle()
        return demand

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

    def _load_apple_disk_cache(self):
        cache_path = self.photo_dir / "apple_music_cache.json"
        with self.apple_lock:
            if isinstance(self.apple_mem_cache, dict) and self.apple_mem_cache_path == cache_path:
                return self.apple_mem_cache
            self.apple_mem_cache_path = cache_path
            try:
                raw = json.loads(cache_path.read_text(encoding="utf-8"))
                if isinstance(raw, dict):
                    raw.setdefault("artists", {})
                    raw.setdefault("albums", {})
                    self.apple_mem_cache = raw
                    return raw
            except (OSError, ValueError):
                pass
            self.apple_mem_cache = {"artists": {}, "albums": {}}
            return self.apple_mem_cache

    def _save_apple_disk_cache(self, data):
        cache_path = self.photo_dir / "apple_music_cache.json"
        with self.apple_lock:
            self.apple_mem_cache = data
            self.apple_mem_cache_path = cache_path
            try:
                self.photo_dir.mkdir(parents=True, exist_ok=True)
                tmp = cache_path.with_suffix(".tmp")
                tmp.write_text(json.dumps(data), encoding="utf-8")
                os.replace(tmp, cache_path)
            except OSError:
                pass

    def _fetch_itunes_artist_entry(self, name, idx=0):
        clean_name = str(name or "").strip()[:80]
        pal = ARTIST_ACCENT_PRESETS[idx % len(ARTIST_ACCENT_PRESETS)]
        fallback = {
            "v": APPLE_CACHE_VER,
            "name": clean_name or "Artist",
            "subtitle": "Apple Music",
            "artworkPath": "",
            "accent": pal[0],
            "secondary": pal[1],
            "appleUrl": "https://music.apple.com/in/search?term=" + quote(clean_name),
            "albums": [],
            "fetchedAt": int(time.time()),
        }
        if not clean_name:
            return fallback
        try:
            albums = []
            seen_ids = set()
            hero_art = ""
            artist_link = fallback["appleUrl"]
            primary_genre = ""

            def _consume_album_row(r):
                nonlocal hero_art, artist_link, primary_genre
                cid = str(r.get("collectionId") or "")
                cname = str(r.get("collectionName") or "").strip()
                r_artist = str(r.get("artistName") or clean_name).strip()
                c_url = str(r.get("collectionViewUrl") or "")
                if not cid or not cname or cid in seen_ids or not _valid_apple_music_url(c_url):
                    return False
                seen_ids.add(cid)
                art_path = _wrap_apple_art_path(r.get("artworkUrl100"))
                if not hero_art and art_path:
                    hero_art = art_path
                if r.get("artistViewUrl") and _valid_apple_music_url(r.get("artistViewUrl")):
                    artist_link = r.get("artistViewUrl")
                if not primary_genre:
                    primary_genre = str(r.get("primaryGenreName") or "").strip()
                rel = str(r.get("releaseDate") or "")[:4]
                albums.append({
                    "collectionId": cid,
                    "title": cname[:120],
                    "artist": r_artist[:80],
                    "year": rel if rel.isdigit() else "",
                    "trackCount": int(r.get("trackCount") or 0),
                    "artworkPath": art_path,
                    "appleUrl": c_url,
                })
                return True

            # 1. Resolve pinned favorite albums first in exact user-specified order
            pin_ids = FAVORITE_ARTIST_PINS.get(clean_name.lower())
            if pin_ids:
                try:
                    pu = "https://itunes.apple.com/lookup?" + urlencode({"id": ",".join(pin_ids), "country": "IN"})
                    with urlopen(Request(pu, headers={"User-Agent": "PhoneBoxLite/1.0"}), timeout=5) as resp:
                        p_res = json.loads(resp.read().decode("utf-8")).get("results") or []
                    by_id = {str(r.get("collectionId") or ""): r for r in p_res if r.get("collectionId")}
                    for pid in pin_ids:
                        row = by_id.get(pid)
                        if row:
                            _consume_album_row(row)
                except Exception:
                    pass

            # 2. Top up remaining slots (prefer exact artist match & multi-track releases)
            if len(albums) < 6:
                u = "https://itunes.apple.com/search?" + urlencode({"term": clean_name, "country": "IN", "media": "music", "entity": "album", "limit": 12})
                with urlopen(Request(u, headers={"User-Agent": "PhoneBoxLite/1.0"}), timeout=4) as resp:
                    s_res = json.loads(resp.read().decode("utf-8")).get("results") or []
                clean_low = clean_name.lower()
                ranked = sorted(
                    s_res,
                    key=lambda r: (
                        0 if clean_low in str(r.get("artistName") or "").lower() else 1,
                        0 if int(r.get("trackCount") or 0) > 1 else 1,
                    ),
                )
                for r in ranked:
                    _consume_album_row(r)
                    if len(albums) >= 6:
                        break

            top_sub = (albums[0]["title"] + ((" · " + primary_genre) if primary_genre else "")) if albums else (primary_genre or "Apple Music")
            return {
                "v": APPLE_CACHE_VER,
                "name": clean_name,
                "subtitle": top_sub[:100],
                "artworkPath": hero_art,
                "accent": pal[0],
                "secondary": pal[1],
                "appleUrl": artist_link,
                "albums": albums,
                "fetchedAt": int(time.time()),
            }
        except Exception:
            return fallback

    def update_favorite_artists(self, action, name):
        act = str(action or "").strip().lower()
        clean_name = str(name or "").strip()[:80]
        if act not in ("add", "remove") or not clean_name:
            return {"ok": False, "error": "Invalid artist request."}
        cur = list(self.load_settings().get("favoriteArtists") or DEFAULT_FAVORITE_ARTISTS)
        if act == "add":
            if not any(x.lower() == clean_name.lower() for x in cur):
                if len(cur) >= 24:
                    return {"ok": False, "error": "Maximum 24 favorite artists allowed."}
                cur.insert(0, clean_name)
        else:
            cur = [x for x in cur if x.lower() != clean_name.lower()]
        saved = self.save_settings({"favoriteArtists": cur})
        return {"ok": True, "favoriteArtists": saved.get("favoriteArtists", cur)}

    def get_apple_library(self, force=False):
        settings = self.load_settings()
        favs = settings.get("favoriteArtists")
        if not isinstance(favs, list) or not favs:
            favs = list(DEFAULT_FAVORITE_ARTISTS)
        clean_favs = []
        seen = set()
        for raw in favs[:24]:
            s = str(raw or "").strip()[:80]
            if s and s.lower() not in seen:
                seen.add(s.lower())
                clean_favs.append(s)
        cache = self._load_apple_disk_cache()
        artists_map = cache.setdefault("artists", {})
        now_sec = int(time.time())
        result = []
        dirty = False
        for i, name in enumerate(clean_favs):
            k = name.lower()
            entry = artists_map.get(k)
            stale = (
                force
                or not isinstance(entry, dict)
                or entry.get("v") != APPLE_CACHE_VER
                or (now_sec - int(entry.get("fetchedAt") or 0)) > 86400
                or (not entry.get("albums") and (now_sec - int(entry.get("fetchedAt") or 0)) > 300)
            )
            if stale:
                entry = self._fetch_itunes_artist_entry(name, i)
                artists_map[k] = entry
                dirty = True
            else:
                pal = ARTIST_ACCENT_PRESETS[i % len(ARTIST_ACCENT_PRESETS)]
                entry = dict(entry)
                entry.setdefault("accent", pal[0])
                entry.setdefault("secondary", pal[1])
            result.append(entry)
        if dirty:
            self._save_apple_disk_cache(cache)
        return {"artists": result, "favoriteArtists": clean_favs}

    def get_apple_album_tracks(self, collection_id, force=False):
        cid = str(collection_id or "").strip()
        if not re.match(r"^\d{3,20}$", cid):
            return {"ok": False, "error": "Invalid album ID."}
        cache = self._load_apple_disk_cache()
        albums_map = cache.setdefault("albums", {})
        now_sec = int(time.time())
        cached = albums_map.get(cid)
        if not force and isinstance(cached, dict) and cached.get("tracks") and (now_sec - int(cached.get("fetchedAt") or 0)) <= 86400:
            return dict(cached, ok=True)
        try:
            u = "https://itunes.apple.com/lookup?" + urlencode({"id": cid, "country": "IN", "entity": "song", "limit": 60})
            with urlopen(Request(u, headers={"User-Agent": "PhoneBoxLite/1.0"}), timeout=5) as resp:
                payload = json.loads(resp.read().decode("utf-8"))
            col_meta = {}
            tracks = []
            for r in (payload.get("results") or []):
                wtype = r.get("wrapperType")
                if wtype == "collection":
                    col_meta = r
                elif wtype == "track" and r.get("kind") == "song":
                    turl = str(r.get("trackViewUrl") or col_meta.get("collectionViewUrl") or "")
                    if not _valid_apple_music_url(turl):
                        continue
                    tracks.append({
                        "trackId": str(r.get("trackId") or ""),
                        "number": int(r.get("trackNumber") or (len(tracks) + 1)),
                        "title": str(r.get("trackName") or "Untitled")[:140],
                        "artist": str(r.get("artistName") or col_meta.get("artistName") or "")[:80],
                        "durationSec": max(0, int(round(float(r.get("trackTimeMillis") or 0) / 1000.0))),
                        "appleUrl": turl,
                    })
            album_url = str(col_meta.get("collectionViewUrl") or (tracks[0]["appleUrl"].split("?")[0] if tracks else ""))
            entry = {
                "collectionId": cid,
                "title": str(col_meta.get("collectionName") or "Album")[:120],
                "artist": str(col_meta.get("artistName") or "")[:80],
                "year": str(col_meta.get("releaseDate") or "")[:4],
                "genre": str(col_meta.get("primaryGenreName") or "")[:40],
                "artworkPath": _wrap_apple_art_path(col_meta.get("artworkUrl100")),
                "appleUrl": album_url if _valid_apple_music_url(album_url) else "",
                "tracks": tracks,
                "fetchedAt": now_sec,
            }
            if len(albums_map) >= 64:
                albums_map.clear()
            albums_map[cid] = entry
            self._save_apple_disk_cache(cache)
            return dict(entry, ok=True)
        except Exception:
            if isinstance(cached, dict):
                return dict(cached, ok=True)
            return {"ok": False, "error": "Could not load album tracks."}

    def search_apple_catalog(self, query):
        q = str(query or "").strip()[:100]
        if not q:
            return {"items": []}
        try:
            u = "https://itunes.apple.com/search?" + urlencode({"term": q, "country": "IN", "media": "music", "entity": "album", "limit": 8})
            with urlopen(Request(u, headers={"User-Agent": "PhoneBoxLite/1.0"}), timeout=4) as resp:
                payload = json.loads(resp.read().decode("utf-8"))
            items = []
            seen_artists = set()
            for r in (payload.get("results") or []):
                aname = str(r.get("artistName") or "").strip()
                cname = str(r.get("collectionName") or "").strip()
                c_url = str(r.get("collectionViewUrl") or "")
                cid = str(r.get("collectionId") or "")
                if not aname or not _valid_apple_music_url(c_url):
                    continue
                items.append({
                    "collectionId": cid,
                    "artist": aname[:80],
                    "title": cname[:120],
                    "genre": str(r.get("primaryGenreName") or "")[:40],
                    "artworkPath": _wrap_apple_art_path(r.get("artworkUrl100")),
                    "appleUrl": c_url,
                    "uniqueArtist": aname.lower() not in seen_artists,
                })
                seen_artists.add(aname.lower())
            return {"items": items}
        except Exception:
            return {"items": []}

    def get_apple_art_bytes(self, img_url):
        u = str(img_url or "").strip()
        if not re.match(r"^https://is\d*-ssl\.mzstatic\.com/[^\s<>\"']+\.(jpg|jpeg|png)$", u, re.I) or len(u) > 300:
            return None
        with self.apple_lock:
            hit = self.apple_art_cache.get(u)
            if hit:
                return hit
        try:
            with urlopen(Request(u, headers={"User-Agent": "PhoneBoxLite/1.0"}), timeout=5) as resp:
                data = resp.read(1600000)
            if len(data) < 256 or len(data) > 1500000:
                return None
            ctype = "image/png" if data.startswith(b"\x89PNG\r\n\x1a\n") else "image/jpeg"
            etag = "apl-" + hashlib.sha256(data).hexdigest()[:12]
            val = (data, ctype, etag)
            with self.apple_lock:
                if len(self.apple_art_cache) >= 64:
                    self.apple_art_cache.clear()
                self.apple_art_cache[u] = val
            return val
        except Exception:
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
                raise ValueError("settings must be a JSON object")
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
            with self._file_cache_lock:
                self._file_cache.pop(("settings", str(self.settings_file)), None)
            self.bump_change()
            return merged

    def reset_appearance_settings(self):
        with self.settings_lock:
            current = self.load_settings()
            fresh = default_user_preferences()
            for preserved in ("city", "photo", "customShortcuts", "favorites", "favoriteArtists", "horoscope"):
                if preserved in current:
                    fresh[preserved] = current[preserved]
            self.photo_dir.mkdir(parents=True, exist_ok=True)
            temporary = self.settings_file.with_suffix(".tmp")
            temporary.write_text(json.dumps(fresh), encoding="utf-8")
            os.replace(temporary, self.settings_file)
            with self._file_cache_lock:
                self._file_cache.pop(("settings", str(self.settings_file)), None)
            self.bump_change()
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

    def _revisions_path(self):
        return self.photo_dir / "revisions.json"

    def _idempotency_path(self):
        return self.photo_dir / "idempotency.json"

    def _devices_path(self):
        return self.photo_dir / "devices.json"

    def _journal_path(self):
        return self.photo_dir / "doc_journal.json"

    def _doc_store_sig(self):
        return (
            str(self.photo_dir),
            str(self.notes_file),
            str(self.focus_file),
            str(self.productivity_file),
        )

    @staticmethod
    def _atomic_write_json(path, obj, prefix="tmp"):
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.parent / ("%s.%s.tmp" % (prefix, secrets.token_hex(6)))
        try:
            with open(tmp, "w", encoding="utf-8") as fh:
                fh.write(json.dumps(obj))
                fh.flush()
                try:
                    os.fsync(fh.fileno())
                except OSError:
                    pass
            os.replace(tmp, path)
        finally:
            tmp.unlink(missing_ok=True)

    def _recover_doc_journal_unlocked(self):
        jp = self._journal_path()
        if not jp.is_file():
            return
        try:
            j = json.loads(jp.read_text(encoding="utf-8"))
            if isinstance(j, dict):
                if j.get("docPath") and j.get("docPayload") is not None:
                    self._atomic_write_json(Path(j["docPath"]), j["docPayload"], prefix="rec_doc")
                if j.get("revsPath") and isinstance(j.get("revisions"), dict):
                    self._atomic_write_json(Path(j["revsPath"]), j["revisions"], prefix="rec_rev")
                if j.get("idemPath") and isinstance(j.get("idempotency"), dict):
                    self._atomic_write_json(Path(j["idemPath"]), j["idempotency"], prefix="rec_idem")
        except (OSError, ValueError, TypeError):
            pass
        finally:
            try:
                jp.unlink(missing_ok=True)
            except OSError:
                pass

    def _read_revisions_unlocked(self):
        defaults = {"notes": 0, "productivity": 0, "focus": 0}
        try:
            data = json.loads(self._revisions_path().read_text(encoding="utf-8"))
            if isinstance(data, dict):
                for k in defaults:
                    if type(data.get(k)) is int and data[k] >= 0:
                        defaults[k] = data[k]
        except (OSError, ValueError):
            pass
        return defaults

    def _read_idempotency_unlocked(self):
        try:
            data = json.loads(self._idempotency_path().read_text(encoding="utf-8"))
            return data if isinstance(data, dict) else {}
        except (OSError, ValueError):
            return {}

    def _read_notes_disk_unlocked(self):
        try:
            data = json.loads(self.notes_file.read_text(encoding="utf-8"))
            return str(data.get("text", ""))[:2000]
        except (OSError, ValueError, AttributeError):
            return ""

    def _read_focus_disk_unlocked(self):
        try:
            val = json.loads(self.focus_file.read_text(encoding="utf-8"))
            if isinstance(val, dict) and all(type(val.get(k)) is int for k in ("duration", "left", "end", "updated")):
                return {k: val[k] for k in ("duration", "left", "end", "updated")}
            return val if isinstance(val, dict) else None
        except (OSError, ValueError):
            return None

    def _read_productivity_disk_unlocked(self):
        try:
            data = json.loads(self.productivity_file.read_text(encoding="utf-8"))
            todos = data.get("todos") if isinstance(data.get("todos"), list) else []
            reminders = data.get("reminders") if isinstance(data.get("reminders"), list) else []
            return {"todos": todos[:60], "reminders": reminders[:40]}
        except (OSError, ValueError, AttributeError):
            return {"todos": [], "reminders": []}

    def _load_doc_store_unlocked(self):
        sig = self._doc_store_sig()
        if self._doc_cache is not None and self._doc_cache_sig == sig:
            return self._doc_cache
        self._recover_doc_journal_unlocked()
        self._doc_cache = {
            "notes": self._read_notes_disk_unlocked(),
            "focus": self._read_focus_disk_unlocked(),
            "productivity": self._read_productivity_disk_unlocked(),
            "revisions": self._read_revisions_unlocked(),
            "idempotency": self._read_idempotency_unlocked(),
        }
        self._doc_cache_sig = sig
        return self._doc_cache

    def _commit_doc_tx_unlocked(self, target_file, doc_disk_obj, revs, idem=None):
        jp = self._journal_path()
        journal = {
            "docPath": str(target_file),
            "docPayload": doc_disk_obj,
            "revsPath": str(self._revisions_path()),
            "revisions": revs,
        }
        if idem is not None:
            journal["idemPath"] = str(self._idempotency_path())
            journal["idempotency"] = idem
        self._atomic_write_json(jp, journal, prefix="jnl")
        self._atomic_write_json(target_file, doc_disk_obj, prefix="doc")
        self._atomic_write_json(self._revisions_path(), revs, prefix="rev")
        if idem is not None:
            self._atomic_write_json(self._idempotency_path(), idem, prefix="idem")
        try:
            jp.unlink(missing_ok=True)
        except OSError:
            pass

    def get_revisions(self):
        with self.doc_lock:
            store = self._load_doc_store_unlocked()
            return dict(store["revisions"])

    @staticmethod
    def _normalize_productivity_payload(payload):
        p = payload if isinstance(payload, dict) else {}
        todos = [
            {"id": str(t.get("id", ""))[:32], "text": str(t.get("text", ""))[:200], "done": bool(t.get("done"))}
            for t in (p.get("todos") or [])[:60] if isinstance(t, dict) and str(t.get("text", "")).strip()
        ]
        reminders = [
            {"id": str(r.get("id", ""))[:32], "text": str(r.get("text", ""))[:200], "time": str(r.get("time", ""))[:16]}
            for r in (p.get("reminders") or [])[:40] if isinstance(r, dict) and str(r.get("text", "")).strip()
        ]
        return {"todos": todos, "reminders": reminders}

    @staticmethod
    def _normalize_focus_payload(payload):
        keys = ("duration", "left", "end", "updated")
        if not isinstance(payload, dict) or any(type(payload.get(k)) is not int for k in keys):
            raise ValueError("Invalid focus payload")
        val = {k: payload[k] for k in keys}
        if not (0 < val["duration"] <= 86400 and 0 <= val["left"] <= val["duration"]
                and 0 <= val["end"] <= 4102444800000 and 0 <= val["updated"] <= 4102444800000):
            raise ValueError("Focus payload out of bounds")
        return val

    def apply_mutation(self, document, payload, mutation_id=None, base_revision=None, client_id=None):
        """Unified atomic, revision-aware, idempotent mutation handler for all transports & desktop writes."""
        if document not in ("notes", "productivity", "focus"):
            raise ValueError("Unknown document")
        mid = str(mutation_id or "").strip()[:64]
        cscope = re.sub(r"[^a-zA-Z0-9._:-]", "", str(client_id or "").strip())[:64] or "legacy"

        if base_revision is not None:
            if type(base_revision) is not int or base_revision < 0:
                raise ValueError("Invalid baseRevision")

        if document == "notes":
            if not isinstance(payload, dict) or not isinstance(payload.get("text", ""), str):
                raise ValueError("Invalid note payload")
            norm_text = str(payload.get("text", ""))[:2000]
            op_obj = {"text": norm_text}
        elif document == "productivity":
            norm_prod = self._normalize_productivity_payload(payload)
            op_obj = norm_prod
        else:
            norm_focus = self._normalize_focus_payload(payload)
            op_obj = {"duration": norm_focus["duration"], "left": norm_focus["left"], "end": norm_focus["end"]}

        op_hash = hashlib.sha256(json.dumps(op_obj, sort_keys=True).encode("utf-8")).hexdigest()[:32]
        should_bump = False
        result = None

        with self.doc_lock:
            store = self._load_doc_store_unlocked()
            revs = store["revisions"]
            idem = store["idempotency"]
            cur_rev = revs.get(document, 0)

            if document == "notes":
                cur_doc = {"text": store["notes"]}
            elif document == "productivity":
                cur_doc = json.loads(json.dumps(store["productivity"]))
            else:
                cur_doc = json.loads(json.dumps(store["focus"])) if store["focus"] is not None else None

            if mid:
                scoped_key = "%s|%s|%s" % (document, cscope, mid)
                hit = idem.get(scoped_key)
                if not isinstance(hit, dict) and isinstance(idem.get(mid), dict):
                    hit = idem.get(mid)
                if isinstance(hit, dict):
                    if hit.get("document") != document:
                        return {"ok": False, "conflict": False, "document": document, "mutationId": mid,
                                "error": "mutationId bound to another document", "revision": cur_rev}
                    if hit.get("opHash") and hit.get("opHash") != op_hash:
                        return {"ok": False, "conflict": False, "document": document, "mutationId": mid,
                                "error": "mutationId reused with different operation payload", "revision": cur_rev}
                    clean_hit = dict(hit, idempotent=True)
                    clean_hit.pop("opHash", None)
                    return clean_hit

            if base_revision is not None and base_revision > cur_rev:
                return {
                    "ok": False, "conflict": True, "reason": "future_revision",
                    "document": document, "mutationId": mid, "revision": cur_rev, "serverDocument": cur_doc,
                }

            if document == "notes":
                differs = (norm_text != store["notes"])
            elif document == "productivity":
                differs = (norm_prod["todos"] != (cur_doc or {}).get("todos", [])
                           or norm_prod["reminders"] != (cur_doc or {}).get("reminders", []))
            else:
                differs = (cur_doc is None) or any(norm_focus[k] != cur_doc.get(k) for k in ("duration", "left", "end"))

            if base_revision is not None and base_revision < cur_rev and differs:
                return {
                    "ok": False, "conflict": True, "document": document,
                    "mutationId": mid, "revision": cur_rev, "serverDocument": cur_doc,
                }

            if document == "focus" and base_revision is None and not mid and cur_doc is not None and cur_doc.get("updated", 0) > norm_focus["updated"]:
                return {
                    "ok": True, "conflict": False, "document": document, "mutationId": mid,
                    "revision": cur_rev, "saved": cur_doc, "ts": int(time.time() * 1000),
                }

            if not differs:
                new_rev = cur_rev
                saved = cur_doc
                if document == "focus" and norm_focus.get("updated", 0) > (cur_doc or {}).get("updated", 0):
                    saved = dict(norm_focus)
                    store["focus"] = dict(saved)
                result = {
                    "ok": True, "conflict": False, "document": document, "mutationId": mid,
                    "revision": new_rev, "saved": saved, "ts": int(time.time() * 1000),
                }
                if mid:
                    scoped_key = "%s|%s|%s" % (document, cscope, mid)
                    idem[scoped_key] = dict(result, opHash=op_hash)
                    if len(idem) > 128:
                        keep = sorted(idem.keys(), key=lambda k: idem[k].get("ts", 0))[-96:]
                        idem = {k: idem[k] for k in keep}
                        store["idempotency"] = idem
                    self._atomic_write_json(self._idempotency_path(), idem, prefix="idem")
                return result

            now_ms = int(time.time() * 1000)
            new_rev = cur_rev + 1
            revs[document] = new_rev

            if document == "notes":
                target_file = self.notes_file
                disk_obj = {"text": norm_text, "at": now_ms}
                store["notes"] = norm_text
                saved = {"text": norm_text}
            elif document == "productivity":
                target_file = self.productivity_file
                disk_obj = {"todos": norm_prod["todos"], "reminders": norm_prod["reminders"], "at": now_ms}
                store["productivity"] = json.loads(json.dumps(norm_prod))
                saved = json.loads(json.dumps(disk_obj))
            else:
                target_file = self.focus_file
                eff_updated = norm_focus["updated"]
                if base_revision is not None and cur_doc is not None and eff_updated <= cur_doc.get("updated", 0):
                    eff_updated = cur_doc["updated"] + 1
                disk_obj = {
                    "duration": norm_focus["duration"],
                    "left": norm_focus["left"],
                    "end": norm_focus["end"],
                    "updated": eff_updated,
                }
                store["focus"] = dict(disk_obj)
                saved = dict(disk_obj)

            result = {
                "ok": True, "conflict": False, "document": document, "mutationId": mid,
                "revision": new_rev, "saved": saved, "ts": now_ms,
            }
            idem_to_write = None
            if mid:
                scoped_key = "%s|%s|%s" % (document, cscope, mid)
                idem[scoped_key] = dict(result, opHash=op_hash)
                if len(idem) > 128:
                    keep = sorted(idem.keys(), key=lambda k: idem[k].get("ts", 0))[-96:]
                    idem = {k: idem[k] for k in keep}
                    store["idempotency"] = idem
                idem_to_write = idem

            self._commit_doc_tx_unlocked(target_file, disk_obj, dict(revs), idem_to_write)
            should_bump = True

        if should_bump:
            self.bump_change()
        return result

    def _read_devices_unlocked(self):
        dp = str(self._devices_path())
        if self._devices_cache is not None and self._devices_cache_path == dp:
            return self._devices_cache
        try:
            data = json.loads(self._devices_path().read_text(encoding="utf-8"))
            devs = data if isinstance(data, dict) else {}
        except (OSError, ValueError):
            devs = {}
        self._devices_cache = devs
        self._devices_cache_path = dp
        return devs

    def _write_devices_unlocked(self, devs):
        self._devices_cache = devs
        self._devices_cache_path = str(self._devices_path())
        self._atomic_write_json(self._devices_path(), devs, prefix="dev")

    def issue_device_key(self, device_id=None, device_name=None):
        did = re.sub(r"[^a-zA-Z0-9._:-]", "", str(device_id or "").strip())[:64]
        if not did or len(did) < 4:
            return {"key": self.token, "deviceId": None}
        dname = str(device_name or "PhoneBox Tablet").strip()[:64]
        with self.device_lock:
            devs = self._read_devices_unlocked()
            now_ms = int(time.time() * 1000)
            rec = devs.get(did) or {}
            key = rec.get("key")
            prev_gen = int(rec.get("credGen") or 0)
            if not isinstance(key, str) or len(key) != 64 or rec.get("revoked"):
                key = secrets.token_hex(32)
            cred_gen = prev_gen + 1 if (prev_gen == 0 or rec.get("revoked")) else prev_gen
            devs[did] = {
                "deviceId": did,
                "name": dname,
                "key": key,
                "createdAt": rec.get("createdAt") or now_ms,
                "lastSeenAt": now_ms,
                "revoked": False,
                "credGen": cred_gen,
            }
            self._write_devices_unlocked(devs)
            return {"key": key, "deviceId": did, "credGen": cred_gen}

    def authenticate_request(self, supplied_key, device_id=None):
        """Return (ok, auth_kind, canon_device_id, cred_gen). Enforces strict key<->deviceId binding."""
        if not isinstance(supplied_key, str) or len(supplied_key) != 64:
            return False, None, None, 0
        did = re.sub(r"[^a-zA-Z0-9._:-]", "", str(device_id or "").strip())[:64]
        sup_b = supplied_key.encode("utf-8")
        with self.device_lock:
            devs = self._read_devices_unlocked()
            if did and did in devs:
                rec = devs[did]
                if not isinstance(rec, dict) or rec.get("revoked"):
                    return False, None, None, 0
                dk = rec.get("key", "")
                if isinstance(dk, str) and len(dk) == 64 and hmac.compare_digest(sup_b, dk.encode("utf-8")):
                    now_m = time.monotonic()
                    now_ms = int(time.time() * 1000)
                    rec["lastSeenAt"] = now_ms
                    if now_m - self._last_seen_persist_at.get(did, 0.0) >= 60.0:
                        self._last_seen_persist_at[did] = now_m
                        self._write_devices_unlocked(devs)
                    return True, "device", did, int(rec.get("credGen") or 1)
                return False, None, None, 0

            matched_enrolled = False
            for rec in devs.values():
                if not isinstance(rec, dict):
                    continue
                dk = rec.get("key", "")
                if isinstance(dk, str) and len(dk) == 64 and hmac.compare_digest(sup_b, dk.encode("utf-8")):
                    matched_enrolled = True
            if matched_enrolled:
                return False, None, None, 0

            if hmac.compare_digest(sup_b, self.token.encode("utf-8")):
                return True, "master", did, self._master_cred_gen
        return False, None, None, 0

    def is_session_active(self, client_meta):
        if not isinstance(client_meta, dict):
            return False
        kind = client_meta.get("authKind")
        did = client_meta.get("deviceId") or ""
        cgen = int(client_meta.get("credGen") or 0)
        with self.device_lock:
            if kind == "master":
                return cgen == self._master_cred_gen
            if kind == "device":
                devs = self._read_devices_unlocked()
                rec = devs.get(did)
                if not isinstance(rec, dict) or rec.get("revoked"):
                    return False
                return int(rec.get("credGen") or 1) == cgen
        return False

    def validate_key(self, supplied_key, device_id=None):
        ok, _, _, _ = self.authenticate_request(supplied_key, device_id=device_id)
        return ok

    def _check_replay_and_freshness(self, scope, ts_str, nonce, channel="http"):
        try:
            ts_ms = int(ts_str)
            now_ms = int(time.time() * 1000)
            if abs(now_ms - ts_ms) > 300000:
                return False
        except (ValueError, TypeError):
            return False
        if not isinstance(nonce, str) or len(nonce) < 8 or len(nonce) > 64:
            return False
        clean_nonce = re.sub(r"[^a-zA-Z0-9._-]", "", nonce)
        if len(clean_nonce) != len(nonce):
            return False
        key = "%s|%s|%s" % (channel, scope or "master", clean_nonce)
        now_m = time.monotonic()
        with self.nonce_lock:
            if len(self.recent_nonces) > 1024:
                self.recent_nonces = {k: v for k, v in self.recent_nonces.items() if now_m - v < 300.0}
                if len(self.recent_nonces) > 4096:
                    newest = sorted(self.recent_nonces.items(), key=lambda kv: kv[1], reverse=True)[:2048]
                    self.recent_nonces = dict(newest)
            prev = self.recent_nonces.get(key)
            if prev is not None and (now_m - prev) < 300.0:
                return False
            self.recent_nonces[key] = now_m
        return True

    def verify_http_signature(self, key, method, path, ts_str, nonce, sig_hex, body=b"", device_id="", require_sig=False):
        if not sig_hex:
            return not require_sig
        if not isinstance(sig_hex, str) or len(sig_hex) != 64:
            return False
        if not self._check_replay_and_freshness(device_id or "master", ts_str, nonce, channel="http"):
            return False
        body_hash = hashlib.sha256(body or b"").hexdigest()
        canonical = "v1|%s|%s|%s|%s|%s" % (method.upper(), path, ts_str, nonce, body_hash)
        expected = hmac.new(key.encode("utf-8"), canonical.encode("utf-8"), hashlib.sha256).hexdigest()
        return hmac.compare_digest(expected.encode("ascii"), sig_hex.lower().encode("ascii"))

    def verify_tcp_proof(self, key, device_id, ts_str, nonce, proof_hex, require_proof=False):
        if not proof_hex:
            return not require_proof
        if not isinstance(proof_hex, str) or len(proof_hex) != 64:
            return False
        if not self._check_replay_and_freshness(device_id or "master", ts_str, nonce, channel="tcp"):
            return False
        canonical = "tcp-v1|%s|%s|%s" % (device_id or "", ts_str, nonce)
        expected = hmac.new(key.encode("utf-8"), canonical.encode("utf-8"), hashlib.sha256).hexdigest()
        return hmac.compare_digest(expected.encode("ascii"), proof_hex.lower().encode("ascii"))

    def list_devices_redacted(self):
        with self.device_lock:
            devs = self._read_devices_unlocked()
            snapshot = list(devs.items())
        out = []
        for did, rec in snapshot:
            if not isinstance(rec, dict):
                continue
            k = str(rec.get("key", ""))
            out.append({
                "deviceId": did,
                "name": rec.get("name", did),
                "keyHint": ("..." + k[-4:]) if len(k) >= 4 else "",
                "createdAt": rec.get("createdAt", 0),
                "lastSeenAt": rec.get("lastSeenAt", 0),
                "revoked": bool(rec.get("revoked")),
            })
        return out

    def revoke_device(self, device_id):
        did = re.sub(r"[^a-zA-Z0-9._:-]", "", str(device_id or "").strip())[:64]
        with self.device_lock:
            devs = self._read_devices_unlocked()
            if did not in devs:
                return False
            devs[did]["revoked"] = True
            devs[did]["credGen"] = int(devs[did].get("credGen") or 1) + 1
            self._write_devices_unlocked(devs)
        if self.native_bridge and hasattr(self.native_bridge, "invalidate_device"):
            self.native_bridge.invalidate_device(did)
        return True

    def rotate_keys(self, device_id=None):
        did = re.sub(r"[^a-zA-Z0-9._:-]", "", str(device_id or "").strip())[:64]
        with self.device_lock:
            if did:
                devs = self._read_devices_unlocked()
                if did not in devs:
                    return None
                new_key = secrets.token_hex(32)
                devs[did]["key"] = new_key
                devs[did]["revoked"] = False
                devs[did]["credGen"] = int(devs[did].get("credGen") or 1) + 1
                self._write_devices_unlocked(devs)
                res = {"deviceId": did, "keyHint": "..." + new_key[-4:]}
            else:
                self.token = secrets.token_hex(32)
                self._master_cred_gen += 1
                try:
                    if self.connection_file.parent.exists():
                        self._atomic_write_json(self.connection_file, {"key": self.token}, prefix="conn")
                except OSError:
                    pass
                res = {"masterRotated": True, "keyHint": "..." + self.token[-4:]}
        if self.native_bridge:
            if did and hasattr(self.native_bridge, "invalidate_device"):
                self.native_bridge.invalidate_device(did)
            elif not did and hasattr(self.native_bridge, "invalidate_all"):
                self.native_bridge.invalidate_all()
        if not did:
            self.release_renderer()
        return res

    def read_notes(self):
        with self.doc_lock:
            store = self._load_doc_store_unlocked()
            return store["notes"]

    def write_notes(self, text):
        res = self.apply_mutation("notes", {"text": str(text)[:2000]}, client_id="legacy")
        return res.get("saved", {}).get("text", "")

    def read_focus(self):
        with self.doc_lock:
            store = self._load_doc_store_unlocked()
            f = store["focus"]
            return json.loads(json.dumps(f)) if f is not None else None

    def write_focus(self, value):
        res = self.apply_mutation("focus", value, client_id="legacy")
        return res.get("saved")

    def read_productivity(self):
        with self.doc_lock:
            store = self._load_doc_store_unlocked()
            return json.loads(json.dumps(store["productivity"]))

    def write_productivity(self, payload):
        res = self.apply_mutation("productivity", payload, client_id="legacy")
        return res.get("saved")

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
            demand = self.reconcile_media_demand()
            active = demand["active"]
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
            self.stop_sampling.wait(demand["interval"])

    def server_close(self):
        self.stop_sampling.set()
        if self.native_bridge:
            self.native_bridge.close()
        closing = None
        with self.renderer_lock:
            closing = self._closing_thread
        if closing and closing.is_alive():
            closing.join(timeout=5.5)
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
            if "@" in host or "/" in host or "\\" in host:
                raise ValueError("Invalid Host")
            parsed = urlsplit("http://" + host)
            with self.server.hosts_lock:
                known_host = parsed.hostname in self.server.allowed_hosts
            if not known_host:
                fresh_addrs = local_addresses()
                with self.server.hosts_lock:
                    self.server.allowed_hosts.update(fresh_addrs)
                    known_host = parsed.hostname in self.server.allowed_hosts
            valid_host = known_host and (parsed.port or 80) == self.server.server_port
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
        supplied = self.headers.get("X-PhoneBox-Key", "")
        device_id = self.headers.get("X-PhoneBox-Device", "")
        ok, auth_kind, canon_did, _ = self.server.authenticate_request(supplied, device_id=device_id)
        if not ok:
            return False
        split_u = urlsplit(self.path)
        path_with_query = (split_u.path or "/") + ("?" + split_u.query if split_u.query else "")
        sig = self.headers.get("X-PhoneBox-Sig", "")
        body = getattr(self, "_cached_body", b"")
        if not self.server.verify_http_signature(
            supplied, self.command, path_with_query,
            self.headers.get("X-PhoneBox-Ts", ""), self.headers.get("X-PhoneBox-Nonce", ""),
            sig, body, device_id=canon_did or "", require_sig=(auth_kind == "device"),
        ):
            return False
        self._auth_client_id = ("dev:" + canon_did) if canon_did else ("master:" + self.client_address[0])
        return True

    def _has_client_auth_headers(self):
        return any(
            h in self.headers
            for h in ("X-PhoneBox-Key", "X-PhoneBox-Sig", "X-PhoneBox-Device", "X-PhoneBox-Ts", "X-PhoneBox-Nonce")
        )

    def has_key_or_local(self):
        # USB-forwarded connections originate from 127.0.0.1 too; if client credentials/sig headers are present, validate them!
        if self._has_client_auth_headers():
            return self.has_key()
        if ipaddress.ip_address(self.client_address[0]).is_loopback:
            self._auth_client_id = "local:" + self.client_address[0]
            return True
        return False

    def has_media_or_local(self):
        if self._has_client_auth_headers():
            return self.has_key()
        return ipaddress.ip_address(self.client_address[0]).is_loopback or self.screen_cookie()

    def screen_cookie(self):
        try:
            cookies = SimpleCookie()
            cookies.load(self.headers.get("Cookie", ""))
            given = cookies["pbl-screen"].value if "pbl-screen" in cookies else ""
            if ":" in given:
                did, dkey = given.split(":", 1)
                ok, _, _, _ = self.server.authenticate_request(dkey, device_id=did)
                return bool(ok)
            return hmac.compare_digest(given.encode("utf-8"), self.server.token.encode("utf-8"))
        except Exception:
            return False

    def cookie_header(self, device_id=None, issued_key=None):
        if device_id and issued_key:
            val = "%s:%s" % (device_id, issued_key)
        else:
            val = self.server.token
        return {"Set-Cookie": "pbl-screen=" + val + "; Path=/; HttpOnly; SameSite=Strict"}

    def do_HEAD(self):
        self._cached_body = b""
        self._head_only = True
        try:
            self._serve_get()
        finally:
            self._head_only = False

    def do_GET(self):
        self._cached_body = b""
        self._head_only = False
        self._serve_get()

    def _serve_get(self):
        if not self.valid_request():
            return
        path = urlsplit(self.path).path
        if path in ("/wallpaper/background", "/wallpaper/foreground", "/photo/background", "/photo/foreground"):
            if not self.has_media_or_local():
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
            if not self.has_media_or_local():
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
        if path == "/api/apple/art":
            if not self.has_media_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            qs = parse_qs(urlsplit(self.path).query)
            img_u = unquote((qs.get("u") or [""])[0])
            art_res = self.server.get_apple_art_bytes(img_u)
            if art_res:
                self.reply_cached(art_res[0], art_res[1], art_res[2])
            else:
                self.reply(404, {"error": "Artwork unavailable"})
            return
        if path == "/api/apple/library":
            if not self.has_key_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            qs = parse_qs(urlsplit(self.path).query)
            force = (qs.get("refresh") or ["0"])[0] == "1"
            self.reply(200, self.server.get_apple_library(force=force))
            return
        if path == "/api/apple/album":
            if not self.has_key_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            qs = parse_qs(urlsplit(self.path).query)
            cid = (qs.get("id") or [""])[0]
            force = (qs.get("refresh") or ["0"])[0] == "1"
            res = self.server.get_apple_album_tracks(cid, force=force)
            self.reply(200 if res.get("ok") else 400, res)
            return
        if path == "/api/apple/search":
            if not self.has_key_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            qs = parse_qs(urlsplit(self.path).query)
            q_str = (qs.get("q") or [""])[0]
            self.reply(200, self.server.search_apple_catalog(q_str))
            return
        if path == "/api/media/art":
            if not self.has_media_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            media = self.server.media.snapshot() if self.server.media else {}
            art = media.get("artwork") or ""
            if isinstance(art, str) and art.startswith("data:image/"):
                try:
                    head, b64 = art.split(",", 1)
                    ctype = "image/png" if "png" in head else "image/jpeg"
                    raw = base64.b64decode(b64, validate=True)
                    etag = hashlib.sha256(raw).hexdigest()[:16]
                    self.reply_cached(raw, ctype, etag)
                    return
                except (ValueError, TypeError):
                    pass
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
            with self.server.pair_lock:
                if time.monotonic() > self.server.pin_expires:
                    self.server.pin = "%06d" % secrets.randbelow(1000000)
                    self.server.pin_expires = time.monotonic() + 15 * 60
                cur_pin = self.server.pin
            addresses = local_addresses() or ["127.0.0.1"]
            address = "http://%s:%s/" % (addresses[0], self.server.server_port)
            page = (ROOT / "static" / "setup.html").read_text(encoding="utf-8")
            city = self.server.load_settings().get("city", "")
            page = page.replace("{{ADDRESS}}", html.escape(address)).replace("{{PIN}}", cur_pin).replace("{{CITY}}", html.escape(city))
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
            qs_s = urlsplit(self.path).query
            st_screen = self.headers.get("X-PhoneBox-Screen", "")
            for part in qs_s.split("&"):
                if part.startswith("screen="):
                    st_screen = part[7:]
            st_screen = re.sub(r"[^a-z_]", "", st_screen)[:24]
            self.server.touch_client(screen=st_screen or None)
            self.server.reconcile_media_demand()
            with self.server.state_lock:
                state = self.server.state
                if state:
                    state = dict(state, ageMs=max(0, int(time.time() * 1000) - state["at"]))
                    media_wanted = (not st_screen) or (st_screen in ("music", "artists", "home", "modular", "robot", "apps"))
                    raw_st_m = (self.server.media.snapshot() if media_wanted else self.server.media.peek_passive()) if self.server.media else None
                    state["media"] = self.server.enrich_media(raw_st_m, strip_b64=False)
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
            query = urlsplit(self.path).query
            params = {}
            for item in query.split("&"):
                if "=" in item:
                    k, v = item.split("=", 1)
                    params[k] = v
            screen = re.sub(r"[^a-z_]", "", params.get("screen", "") or self.headers.get("X-PhoneBox-Screen", ""))[:24]
            perf = re.sub(r"[^a-z]", "", params.get("perf", "") or self.headers.get("X-PhoneBox-Perf", ""))[:16]
            dev_tag = self.headers.get("X-PhoneBox-Device", "") or self.client_address[0]
            self.server.touch_client(screen=screen or None, perf=perf or None, client_id="http:" + dev_tag)
            self.server.reconcile_media_demand()
            with self.server.state_lock:
                state = dict(self.server.state) if self.server.state else {"host": socket.gethostname(), "at": int(time.time() * 1000)}
            media_facing = screen in ("music", "artists", "home", "modular", "robot", "apps")
            if self.server.media:
                raw_media = self.server.media.snapshot() if media_facing else self.server.media.peek_passive()
            else:
                raw_media = None
            media = self.server.enrich_media(raw_media, strip_b64=True)
            state["ageMs"] = max(0, int(time.time() * 1000) - state.get("at", int(time.time() * 1000)))
            state["media"] = media
            state["weather"] = self.server.current_weather()
            state["horoscope"] = self.server.peek_horoscope()
            state["album"] = self.server.list_album()
            state["note"] = self.server.read_notes()
            state["productivity"] = self.server.read_productivity()
            state["focus"] = self.server.read_focus()
            state["revisions"] = self.server.get_revisions()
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
            if not self.has_key_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            self.reply(200, {"items": WALLPAPER_CATALOG, "album": self.server.list_album()})
            return
        if path == "/api/settings":
            if not self.has_key_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            self.reply(200, self.server.load_settings())
            return
        if path == "/api/productivity":
            if not self.has_key_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            prod = self.server.read_productivity()
            prod["revision"] = self.server.get_revisions().get("productivity", 0)
            self.reply(200, prod)
            return
        if path == "/api/migrate/export":
            if not self.has_key_or_local():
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
                "revisions": self.server.get_revisions(),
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
            if not self.has_key_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            with self.server.state_lock:
                st = dict(self.server.state) if self.server.state else {}
            self.reply(200, {
                "apiVersion": 1,
                "host": socket.gethostname(),
                "port": self.server.server_port,
                "streamPort": self.server.native_bridge.stream_port if self.server.native_bridge else None,
                "streamClients": self.server.native_bridge.active_count() if self.server.native_bridge else 0,
                "desktopRendererActive": bool(self.server.renderer and self.server.renderer.snapshot()),
                "mediaWorkerActive": bool(self.server.media and self.server.media.process and self.server.media.process.poll() is None),
                "clientScreen": self.server.client_screen,
                "clientPerf": self.server.client_perf,
                "demand": self.server.effective_demand(),
                "cpu": st.get("cpu"),
                "memory": st.get("memory"),
                "uptimeSec": st.get("uptimeSec"),
            })
            return
        if path == "/api/core/v1/capabilities":
            if not self.has_key_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            self.reply(200, {
                "apiVersion": 1,
                "minAndroidApi": 17,
                "transports": ["tcp-ndjson-v2", "http-json-v1", "usb-adb-v1"],
                "features": ["delta-state", "offline-notes", "offline-productivity", "focus-deadline", "asset-cache", "acked-outbox-v1", "chunked-fetch-v1", "device-keys-v1"],
                "resourcePolicy": {"renderer": "on-demand", "mediaWorker": "media-screens-only", "telemetry": "screen-aware"},
            })
            return
        if path == "/api/core/v1/snapshot":
            if not self.has_key_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            self.reply(200, {
                "apiVersion": 1,
                "changeSeq": self.server.get_change_seq(),
                "revisions": self.server.get_revisions(),
                "documents": {
                    "notes": {"text": self.server.read_notes()},
                    "productivity": self.server.read_productivity(),
                    "focus": self.server.read_focus(),
                },
                "settings": self.server.load_settings(),
                "offlineSafe": True,
            })
            return
        if path == "/api/local/devices":
            if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                self.reply(403, {"error": "Manage paired devices on the computer itself."})
                return
            self.reply(200, {"devices": self.server.list_devices_redacted()})
            return
        if path.startswith("/wallpapers/"):
            name = path[12:]
            if not re.match(r"^[a-z0-9-]+\.(jpg|png)$", name):
                self.reply(404, {"error": "Not found"})
                return
            if not self.has_media_or_local():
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
            self.reply(200, {"focus": self.server.read_focus(), "revision": self.server.get_revisions().get("focus", 0)})
            return
        if path == "/api/notes":
            if not self.has_key():
                self.reply(401, {"error": "Enter the pairing code shown on your computer."})
                return
            self.reply(200, {"text": self.server.read_notes(), "revision": self.server.get_revisions().get("notes", 0)})
            return
        if path == "/api/album":
            if not self.has_key_or_local():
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
            if not self.has_key_or_local():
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
            if not self.has_media_or_local():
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
        self._cached_body = b""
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
                self.server.bump_change()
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
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if 0 < length <= 256:
                    self.rfile.read(length)
                elif length < 0 or length > 256:
                    raise ValueError()
            except (ValueError, OSError):
                self.reply(400, {"error": "Invalid request."})
                return
            if self.server.album_dir.is_dir():
                for item in self.server.album_dir.iterdir():
                    if item.is_file():
                        item.unlink(missing_ok=True)
            self.server.bump_change()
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
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 256:
                    raise ValueError()
                raw = self.rfile.read(length)
                self._cached_body = raw
                if not self.has_key():
                    self.reply(401, {"error": "Pair the display first."})
                    return
                data = json.loads(raw)
                view = data.get("view")
                if view not in ("home", "apps", "clock", "photos", "music", "artists", "horoscope", "robot", "focus", "notes", "weather", "settings"):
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
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 2048:
                    raise ValueError()
                raw = self.rfile.read(length)
                self._cached_body = raw
                if not self.has_key():
                    self.reply(401, {"error": "Pair the display first."})
                    return
                value = json.loads(raw)
                keys = ("duration", "left", "end", "updated")
                if not isinstance(value, dict) or any(type(value.get(k)) is not int for k in keys):
                    raise ValueError()
                if not (0 < value["duration"] <= 86400 and 0 <= value["left"] <= value["duration"] and
                        0 <= value["end"] <= 4102444800000 and 0 <= value["updated"] <= 4102444800000):
                    raise ValueError()
                mid = value.get("mutationId")
                base_rev = value.get("baseRevision")
                c_id = getattr(self, "_auth_client_id", "local")
                res = self.server.apply_mutation("focus", {k: value[k] for k in keys}, mutation_id=mid, base_revision=base_rev, client_id=c_id)
                if res.get("conflict"):
                    self.reply(409, res)
                elif not res.get("ok"):
                    self.reply(400, res)
                elif mid is not None or base_rev is not None:
                    self.reply(200, {"ok": True, "focus": res["saved"], "mutationId": res["mutationId"], "revision": res["revision"], "idempotent": bool(res.get("idempotent"))})
                else:
                    self.reply(200, {"focus": res["saved"], "revision": res["revision"]})
            except (ValueError, OSError, UnicodeError):
                self.reply(400, {"error": "Could not save timer."})
            return
        if self.path == "/api/notes":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 8192:
                    raise ValueError()
                raw = self.rfile.read(length)
                self._cached_body = raw
                data = json.loads(raw)
                if not isinstance(data, dict) or not isinstance(data.get("text"), str):
                    raise ValueError()
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid note."})
                return
            if not self.has_key_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            try:
                mid = data.get("mutationId")
                base_rev = data.get("baseRevision")
                c_id = getattr(self, "_auth_client_id", "local")
                res = self.server.apply_mutation("notes", data, mutation_id=mid, base_revision=base_rev, client_id=c_id)
                if res.get("conflict"):
                    self.reply(409, res)
                elif not res.get("ok"):
                    self.reply(400, res)
                elif mid is not None or base_rev is not None:
                    self.reply(200, {"ok": True, "mutationId": res["mutationId"], "revision": res["revision"], "idempotent": bool(res.get("idempotent"))})
                else:
                    self.reply(200, {"ok": True, "revision": res["revision"]})
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid note."})
            return
        if self.path == "/api/settings":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 16384:
                    raise ValueError()
                raw = self.rfile.read(length)
                self._cached_body = raw
                if not self.has_key_or_local():
                    self.reply(401, {"error": "Pair the display first."})
                    return
                data = json.loads(raw)
                if not isinstance(data, dict):
                    raise ValueError()
                # Prevent remote or USB-authenticated tablet from modifying desktop-only city/customShortcuts
                if self._has_client_auth_headers() or not ipaddress.ip_address(self.client_address[0]).is_loopback:
                    data.pop("customShortcuts", None)
                    data.pop("city", None)
                saved = self.server.save_settings(data)
                self.reply(200, saved)
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid settings."})
            return
        if self.path == "/api/settings/reset":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if length < 0 or length > 256:
                    raise ValueError()
                self._cached_body = self.rfile.read(length) if length > 0 else b""
            except (ValueError, OSError):
                self.reply(400, {"error": "Invalid request."})
                return
            if not self.has_key_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            self.reply(200, self.server.reset_appearance_settings())
            return
        if self.path == "/api/apple/favorites":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 2048:
                    raise ValueError()
                raw = self.rfile.read(length)
                self._cached_body = raw
                if not self.has_key_or_local():
                    self.reply(401, {"error": "Pair the display first."})
                    return
                data = json.loads(raw)
                if not isinstance(data, dict):
                    raise ValueError()
                res = self.server.update_favorite_artists(data.get("action"), data.get("name"))
                self.reply(200 if res.get("ok") else 400, res)
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid artist request."})
            return
        if self.path == "/api/horoscope":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 256:
                    raise ValueError()
                raw = self.rfile.read(length)
                self._cached_body = raw
                if not self.has_key_or_local():
                    self.reply(401, {"error": "Pair the display first."})
                    return
                data = json.loads(raw)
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
                if raw_urls and not clean:
                    self.reply(400, {"error": "Use a valid ID and http/https URL."})
                    return
                self.server.save_settings({"customShortcuts": clean})
                self.reply(200, {"ok": True, "customShortcuts": clean})
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid custom shortcuts."})
            return
        if self.path == "/api/productivity":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 16384:
                    raise ValueError()
                raw = self.rfile.read(length)
                self._cached_body = raw
                if not self.has_key_or_local():
                    self.reply(401, {"error": "Pair the display first."})
                    return
                data = json.loads(raw)
                if not isinstance(data, dict):
                    raise ValueError()
                mid = data.get("mutationId")
                base_rev = data.get("baseRevision")
                c_id = getattr(self, "_auth_client_id", "local")
                res = self.server.apply_mutation("productivity", data, mutation_id=mid, base_revision=base_rev, client_id=c_id)
                if res.get("conflict"):
                    self.reply(409, res)
                elif not res.get("ok"):
                    self.reply(400, res)
                elif mid is not None or base_rev is not None:
                    saved = dict(res["saved"], ok=True, mutationId=res["mutationId"], revision=res["revision"], idempotent=bool(res.get("idempotent")))
                    self.reply(200, saved)
                else:
                    saved = dict(res["saved"], revision=res["revision"])
                    self.reply(200, saved)
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid productivity data."})
            return
        if self.path == "/api/local/devices/revoke":
            if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                self.reply(403, {"error": "Revoke devices on the computer itself."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 512:
                    raise ValueError()
                data = json.loads(self.rfile.read(length))
                ok = self.server.revoke_device(data.get("deviceId") if isinstance(data, dict) else "")
                self.reply(200 if ok else 404, {"ok": ok})
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid device request."})
            return
        if self.path == "/api/local/keys/rotate":
            if not ipaddress.ip_address(self.client_address[0]).is_loopback:
                self.reply(403, {"error": "Rotate keys on the computer itself."})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if length < 0 or length > 512:
                    raise ValueError()
                data = json.loads(self.rfile.read(length)) if length > 0 else {}
                res = self.server.rotate_keys(data.get("deviceId") if isinstance(data, dict) else None)
                if res is None:
                    self.reply(404, {"ok": False, "error": "Device not found."})
                else:
                    self.reply(200, dict(res, ok=True))
            except (ValueError, UnicodeError, OSError):
                self.reply(400, {"error": "Invalid key rotation request."})
            return
        if self.path == "/api/client-log":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if length < 0 or length > 2048:
                    raise ValueError()
                raw = self.rfile.read(length) if length > 0 else b""
                self._cached_body = raw
            except (ValueError, OSError):
                self.reply(400, {"error": "Invalid log."})
                return
            if not self.has_key_or_local():
                self.reply(401, {"error": "Pair the display first."})
                return
            try:
                if raw:
                    info = json.loads(raw)
                    print(f"[TABLET-LOG] {self.client_address[0]} {info}", flush=True)
            except (ValueError, UnicodeError):
                pass
            self.reply(200, {"ok": True})
            return
        if self.path == "/screen/mode":
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 < length <= 256:
                    raise ValueError()
                raw = self.rfile.read(length)
                self._cached_body = raw
                data = json.loads(raw)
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
            try:
                length = int(self.headers.get("Content-Length", "0"))
                if 0 < length <= 256:
                    self.rfile.read(length)
                elif length < 0 or length > 256:
                    raise ValueError()
            except (ValueError, OSError):
                self.reply(400, {"error": "Invalid request."})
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
            if not 0 < length <= 384:
                raise ValueError()
            # Consume the bounded body before replying. Closing a Windows socket with
            # unread request bytes can reset it and discard the error response.
            raw = self.rfile.read(length)
        except (ValueError, OSError):
            self.reply(400, {"error": "Enter the six-digit code from your computer."})
            return
        now = time.monotonic()
        address = self.client_address[0]
        if not self.server.pairing_allowed(address, now):
            self.reply(429, {"error": "Too many attempts. Wait a minute and try again."})
            return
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
            self.server.pairing_failed(address, now)
            self.reply(410, {"error": "Code expired. Restart the companion on your computer for a new code."})
        elif hmac.compare_digest(code.encode("utf-8"), self.server.pin.encode("utf-8")):
            self.server.pairing_succeeded(address)
            issued = self.server.issue_device_key(
                data.get("deviceId") if isinstance(data, dict) else None,
                data.get("deviceName") if isinstance(data, dict) else None,
            )
            self.reply(200, issued, headers=self.cookie_header(issued.get("deviceId"), issued["key"]))
        else:
            self.server.pairing_failed(address, now)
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
            self.server.bump_change()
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
            self.server.bump_change()
            self.reply(200, {"ok": True, "items": self.server.list_album()})
        except (ValueError, OSError):
            self.reply(400, {"error": "Choose a JPEG or PNG under 12 MB."})

    def desktop_action(self):
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 16384:
                raise ValueError()
            raw = self.rfile.read(length)
            self._cached_body = raw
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
            dev_hdr = self.headers.get("X-PhoneBox-Device", "")
            hdr_key = self.headers.get("X-PhoneBox-Key", "")
            ck = self.cookie_header(dev_hdr, hdr_key) if dev_hdr and hdr_key else self.cookie_header()
            self.reply(200, {"ready": bool(renderer and renderer.snapshot()),
                             "width": getattr(renderer, "width", 1024),
                             "height": getattr(renderer, "height", 600)}, headers=ck)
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
        elif data.get("kind") == "apple_music":
            if data.get("action") != "open" or not _valid_apple_music_url(data.get("url")):
                self.reply(400, {"error": "Invalid Apple Music link."})
                return
            try:
                from media import open_apple_music
                open_apple_music(data.get("url"))
                self.reply(200, {"ok": True})
            except (OSError, ValueError):
                self.reply(200, {"ok": False, "error": "Apple Music could not open that link."})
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
            factory = lambda: DesktopRenderer(server.server_port, server.token)
        server = DashboardServer((args.bind, args.port), token, WindowsStats(), renderer_factory=factory)
        server.connection_file = config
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
